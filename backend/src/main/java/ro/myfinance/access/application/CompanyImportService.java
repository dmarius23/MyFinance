package ro.myfinance.access.application;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.stereotype.Service;
import ro.myfinance.company.application.CompanyService;
import ro.myfinance.company.domain.Company;
import ro.myfinance.common.web.ConflictException;

/**
 * Bulk-onboards companies from an accountant's CSV or Excel (.xlsx) file — both are read into the same
 * row/cell grid, so the two formats share one code path from the header row on. Each row creates a
 * company (validated exactly like the create form) and invites the representative(s) the row carries — a
 * primary ({@code rep_*}) and an optional second one ({@code sec_rep_*}). Import is <b>partial</b>: valid
 * non-duplicate rows are committed independently, invalid/duplicate rows are skipped and reported. Lives
 * in {@code access} because a row spans company creation + representative invite (and
 * {@code access} already depends on {@code company}), avoiding a module cycle.
 */
@Service
public class CompanyImportService {

    private static final Pattern CUI = Pattern.compile("(RO)?[0-9]{2,10}", Pattern.CASE_INSENSITIVE);
    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");
    /** Canonical column keys (header cells are normalized to letters-only lowercase before matching). */
    private static final List<String> REQUIRED = List.of("name", "cui", "residence", "vat", "taxregime");
    /**
     * Representative slots a row may carry, in order. Each is optional and attempted only when its email
     * cell is non-blank, so a company with a single representative just leaves the second slot empty.
     * Accepting a third would be one more entry here — header cells are normalized to letters-only
     * lowercase, so {@code sec_rep_email} and {@code Sec Rep Email} both match {@code secrepemail}.
     */
    private static final List<RepSlot> REP_SLOTS = List.of(
            new RepSlot("repname", "repemail", "repphone", "representative"),
            new RepSlot("secrepname", "secrepemail", "secrepphone", "second representative"));

    /** One representative slot: its three column keys plus the label used in the per-row report. */
    private record RepSlot(String nameKey, String emailKey, String phoneKey, String label) {}

    /** First bytes of every .xlsx file — it is a zip ("PK\03\04"). We sniff content, never the file name. */
    private static final byte[] XLSX_MAGIC = {0x50, 0x4B, 0x03, 0x04};

    private final CompanyService companies;
    private final RepresentativeService representatives;

    public CompanyImportService(CompanyService companies, RepresentativeService representatives) {
        this.companies = companies;
        this.representatives = representatives;
    }

    public enum Status { CREATED, SKIPPED, INVALID }

    /** One row's outcome (1-based data-line number, the parsed company name, status, and a reason/detail). */
    public record RowResult(int line, String name, Status status, String message) {}

    public record ImportResult(int total, int created, int skipped, int invalid, List<RowResult> rows) {}

    /** Imports a CSV or .xlsx upload; the format is detected from the bytes, not from the file name. */
    public ImportResult importFile(byte[] content) {
        List<List<String>> rows = isXlsx(content)
                ? parseXlsx(content)
                : parse(new String(content, StandardCharsets.UTF_8));
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("The file is empty");
        }
        Map<String, Integer> col = header(rows.get(0));
        List<RowResult> out = new ArrayList<>();
        for (int i = 1; i < rows.size(); i++) {
            List<String> r = rows.get(i);
            if (r.stream().allMatch(String::isBlank)) {
                continue; // ignore blank lines
            }
            out.add(importRow(i, r, col));
        }
        int created = (int) out.stream().filter(x -> x.status() == Status.CREATED).count();
        int skipped = (int) out.stream().filter(x -> x.status() == Status.SKIPPED).count();
        int invalid = (int) out.stream().filter(x -> x.status() == Status.INVALID).count();
        return new ImportResult(out.size(), created, skipped, invalid, out);
    }

    private RowResult importRow(int line, List<String> r, Map<String, Integer> col) {
        String name = cell(r, col, "name");
        String cui = cell(r, col, "cui").toUpperCase(Locale.ROOT);
        boolean anyRepEmail = REP_SLOTS.stream().anyMatch(s -> !cell(r, col, s.emailKey()).isBlank());
        Company company;
        boolean existed;
        try {
            String residence = cell(r, col, "residence");
            String type = normEntityType(cell(r, col, "type"));
            String vat = normVat(cell(r, col, "vat"));
            String regime = normRegime(cell(r, col, "taxregime"));
            boolean employees = normBool(cell(r, col, "hasemployees"));

            require(!name.isBlank(), "Missing company name");
            require(CUI.matcher(cui).matches(), "Invalid CUI '" + cui + "' (2–10 digits, optional RO prefix)");
            require(!residence.isBlank(), "Missing fiscal residence");
            require(vat != null, "VAT must be platitor/neplatitor (or da/nu)");
            require(regime != null, "Tax regime must be micro or profit");

            company = companies.create(name, cui, type, residence, vat, null, regime, employees, null);
            existed = false;
        } catch (ConflictException dup) {
            // Company already exists. If the row also carries a representative, back-fill it onto the
            // existing company (so re-importing the same CSV attaches reps that a prior import missed);
            // otherwise just skip the duplicate.
            if (!anyRepEmail) {
                return new RowResult(line, name, Status.SKIPPED, dup.getMessage());
            }
            company = companies.findByCui(cui).orElse(null);
            if (company == null) {
                return new RowResult(line, name, Status.SKIPPED, dup.getMessage());
            }
            existed = true;
        } catch (RuntimeException e) {
            return new RowResult(line, name, Status.INVALID, e.getMessage());
        }

        Status status = existed ? Status.SKIPPED : Status.CREATED;
        String base = existed ? "Company already existed" : "Company created";

        // Invite each representative the row carries. Soft-fail per slot: one bad entry must never cost
        // us the company, nor the other representative.
        List<String> notes = new ArrayList<>();
        for (RepSlot slot : REP_SLOTS) {
            String repEmail = cell(r, col, slot.emailKey());
            if (repEmail.isBlank()) {
                continue; // slot left empty — the usual case for the second one
            }
            String repName = cell(r, col, slot.nameKey());
            if (repName.isBlank() || !EMAIL.matcher(repEmail).matches()) {
                notes.add(slot.label() + " skipped — invalid name/email");
                continue;
            }
            // Phone is best-effort: normalized to national form, dropped (null) if unrecognized — a bad
            // phone must never cost us the representative.
            String repPhone = normPhone(cell(r, col, slot.phoneKey()));
            try {
                // Bulk import: provision WITHOUT an invite email — the provider rate-limits invite
                // emails, which would otherwise drop every representative after the first. The rep lands
                // in PENDING_INVITE so the accountant can see who still needs one ("Send invite").
                representatives.inviteRepresentative(company.getId(), repName, repEmail, repPhone, false);
                if (existed) {
                    notes.add(slot.label() + " added");
                }
            } catch (RuntimeException e) {
                notes.add(slot.label() + " — " + e.getMessage());
            }
        }
        if (notes.isEmpty()) {
            return new RowResult(line, name, status, existed ? base : null);
        }
        return new RowResult(line, name, status, base + "; " + String.join("; ", notes));
    }

    /**
     * Normalize a Romanian phone to national {@code 0XXXXXXXXX} form, or null when it can't be recognized.
     * Accepts a {@code +40}/{@code 0040}/{@code 40} country prefix, an existing leading {@code 0}, or a
     * bare 9-digit subscriber number (e.g. {@code 712345678}), with spaces/dashes/dots/parentheses.
     */
    static String normPhone(String raw) {
        if (raw == null) {
            return null;
        }
        String d = raw.replaceAll("[\\s.()\\-/]", "");
        if (d.startsWith("+")) {
            d = d.substring(1);
        }
        if (d.startsWith("0040")) {
            d = d.substring(4);
        } else if (d.startsWith("40")) {
            d = d.substring(2);
        } else if (d.startsWith("0")) {
            d = d.substring(1);
        }
        return d.matches("[0-9]{9}") ? "0" + d : null;
    }

    private static void require(boolean ok, String message) {
        if (!ok) {
            throw new IllegalArgumentException(message);
        }
    }

    // ---- value normalization (lenient, Romanian- and English-friendly) ----

    private static String normEntityType(String s) {
        String v = s.trim().toUpperCase(Locale.ROOT);
        return v.isEmpty() ? null : v; // SRL/SA/PFA/ONG — free-text on the model, kept as typed
    }

    private static String normVat(String s) {
        return switch (s.trim().toLowerCase(Locale.ROOT)) {
            case "platitor", "plătitor", "da", "yes", "true", "1", "vat_payer", "vatpayer" -> "VAT_PAYER";
            case "neplatitor", "neplătitor", "nu", "no", "false", "0", "non_vat_payer", "nonvatpayer" -> "NON_VAT_PAYER";
            default -> null;
        };
    }

    private static String normRegime(String s) {
        return switch (s.trim().toLowerCase(Locale.ROOT)) {
            case "micro" -> "MICRO";
            case "profit" -> "PROFIT";
            default -> null;
        };
    }

    private static boolean normBool(String s) {
        return switch (s.trim().toLowerCase(Locale.ROOT)) {
            case "da", "yes", "true", "1" -> true;
            default -> false;
        };
    }

    // ---- CSV parsing ----

    private Map<String, Integer> header(List<String> headerRow) {
        Map<String, Integer> col = new HashMap<>();
        for (int i = 0; i < headerRow.size(); i++) {
            col.put(normHeader(headerRow.get(i)), i);
        }
        List<String> missing = REQUIRED.stream().filter(k -> !col.containsKey(k)).toList();
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("File is missing required columns: " + String.join(", ", missing));
        }
        return col;
    }

    private static String normHeader(String h) {
        return h.toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
    }

    private static String cell(List<String> row, Map<String, Integer> col, String key) {
        Integer i = col.get(key);
        return (i == null || i >= row.size() || row.get(i) == null) ? "" : row.get(i).trim();
    }

    private static boolean isXlsx(byte[] content) {
        if (content.length < XLSX_MAGIC.length) {
            return false;
        }
        return Arrays.equals(content, 0, XLSX_MAGIC.length, XLSX_MAGIC, 0, XLSX_MAGIC.length);
    }

    /**
     * Reads the first sheet of a workbook into the same grid the CSV parser produces. Cells are taken as
     * the text Excel shows (DataFormatter), so a CUI or phone typed as a number arrives as "18547290" and
     * not "1.8547290E7"; formulas are evaluated. Rows are walked by index rather than with the sheet's
     * iterator (which skips empty rows), so a gap in the sheet keeps every later row's reported number
     * aligned with the row the accountant sees in Excel.
     */
    private static List<List<String>> parseXlsx(byte[] content) {
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(content))) {
            Sheet sheet = wb.getSheetAt(0);
            DataFormatter cells = new DataFormatter(Locale.ROOT);
            FormulaEvaluator formulas = wb.getCreationHelper().createFormulaEvaluator();
            List<List<String>> rows = new ArrayList<>();
            for (int i = 0; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                List<String> values = new ArrayList<>();
                for (int c = 0; row != null && c < row.getLastCellNum(); c++) {
                    Cell cell = row.getCell(c);
                    values.add(cell == null ? "" : cells.formatCellValue(cell, formulas).trim());
                }
                rows.add(values); // blank rows are kept so row numbers match, then skipped like blank lines
            }
            return rows;
        } catch (IOException | RuntimeException e) {
            // Password-protected, corrupt, .xls or anything else POI cannot open: one clear 400, not a 500.
            throw new IllegalArgumentException(
                    "Could not read the spreadsheet — save it as .xlsx (or CSV) and try again", e);
        }
    }

    /** Split CSV text into rows of fields. Delimiter auto-detected (; or ,); double-quoted fields honoured. */
    static List<List<String>> parse(String text) {
        String body = text.startsWith("﻿") ? text.substring(1) : text; // strip BOM
        char delim = detectDelimiter(body);
        List<List<String>> rows = new ArrayList<>();
        List<String> field = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < body.length() && body.charAt(i + 1) == '"') { cur.append('"'); i++; }
                    else { inQuotes = false; }
                } else {
                    cur.append(c);
                }
            } else if (c == '"') {
                inQuotes = true;
            } else if (c == delim) {
                field.add(cur.toString()); cur.setLength(0);
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < body.length() && body.charAt(i + 1) == '\n') { i++; }
                field.add(cur.toString()); cur.setLength(0);
                rows.add(field); field = new ArrayList<>();
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0 || !field.isEmpty()) {
            field.add(cur.toString());
            rows.add(field);
        }
        return rows;
    }

    private static char detectDelimiter(String body) {
        int nl = body.indexOf('\n');
        String firstLine = nl < 0 ? body : body.substring(0, nl);
        long semis = firstLine.chars().filter(c -> c == ';').count();
        long commas = firstLine.chars().filter(c -> c == ',').count();
        return semis >= commas ? ';' : ',';
    }
}
