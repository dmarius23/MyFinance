package ro.myfinance.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import ro.myfinance.access.application.CompanyImportService;
import ro.myfinance.access.application.CompanyImportService.Status;
import ro.myfinance.access.application.RepresentativeService;
import ro.myfinance.common.web.ConflictException;
import ro.myfinance.company.application.CompanyService;
import ro.myfinance.company.domain.Company;

class CompanyImportServiceTest {

    private final CompanyService companies = mock(CompanyService.class);
    private final RepresentativeService reps = mock(RepresentativeService.class);
    private final CompanyImportService svc = new CompanyImportService(companies, reps);

    private static byte[] csv(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    /**
     * Builds a real .xlsx the way an accountant's file looks: Strings land in text cells, Numbers in
     * numeric ones (Excel does that to a CUI or a phone typed without a leading zero), and a null row is
     * a gap in the sheet.
     */
    private static byte[] xlsx(Object[]... rows) throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("Firme");
            for (int i = 0; i < rows.length; i++) {
                if (rows[i] == null) {
                    continue;
                }
                Row row = sheet.createRow(i);
                for (int c = 0; c < rows[i].length; c++) {
                    Object v = rows[i][c];
                    if (v instanceof Number n) {
                        row.createCell(c).setCellValue(n.doubleValue());
                    } else {
                        row.createCell(c).setCellValue((String) v);
                    }
                }
            }
            wb.write(out);
            return out.toByteArray();
        }
    }

    private static final Object[] XLSX_HEADER = {
        "name", "cui", "residence", "vat", "tax_regime", "has_employees",
        "rep_name", "rep_email", "rep_phone", "sec_rep_name", "sec_rep_email", "sec_rep_phone"};

    @Test
    void importsValidRowWithLenientValuesAndInvitesRep() {
        Company c = mock(Company.class);
        UUID cid = UUID.randomUUID();
        when(c.getId()).thenReturn(cid);
        when(companies.create(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(c);

        var res = svc.importFile(csv("""
                name;cui;type;residence;vat;tax_regime;has_employees;rep_name;rep_email;rep_phone
                ACME SRL;RO12345678;SRL;Cluj;platitor;micro;da;Ion Pop;ion@acme.ro;0712345678
                """));

        assertThat(res.created()).isEqualTo(1);
        assertThat(res.total()).isEqualTo(1);
        // Lenient mapping: "platitor" → VAT_PAYER, "micro" → MICRO, "da" → true.
        verify(companies).create(eq("ACME SRL"), eq("RO12345678"), eq("SRL"), eq("Cluj"),
                eq("VAT_PAYER"), isNull(), eq("MICRO"), eq(true), isNull());
        verify(reps).inviteRepresentative(eq(cid), eq("Ion Pop"), eq("ion@acme.ro"), eq("0712345678"), eq(false));
    }

    @Test
    void normalizesBareNineDigitPhoneAndInvitesRep() {
        Company c = mock(Company.class);
        UUID cid = UUID.randomUUID();
        when(c.getId()).thenReturn(cid);
        when(companies.create(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(c);

        // Phone "712345678" (9 digits, no leading 0) — the real-world CSV format that used to be rejected.
        var res = svc.importFile(csv("""
                name;cui;residence;vat;tax_regime;rep_name;rep_email;rep_phone
                ACME SRL;RO12345678;Cluj;platitor;micro;Ion Pop;ion@acme.ro;712345678
                """));

        assertThat(res.created()).isEqualTo(1);
        verify(reps).inviteRepresentative(eq(cid), eq("Ion Pop"), eq("ion@acme.ro"), eq("0712345678"), eq(false));
    }

    @Test
    void invitesRepEvenWhenPhoneIsUnrecognized() {
        Company c = mock(Company.class);
        UUID cid = UUID.randomUUID();
        when(c.getId()).thenReturn(cid);
        when(companies.create(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(c);

        var res = svc.importFile(csv("""
                name;cui;residence;vat;tax_regime;rep_name;rep_email;rep_phone
                ACME SRL;RO12345678;Cluj;platitor;micro;Ion Pop;ion@acme.ro;garbage
                """));

        assertThat(res.created()).isEqualTo(1);
        // Bad phone dropped (null) — but the representative is still invited.
        verify(reps).inviteRepresentative(eq(cid), eq("Ion Pop"), eq("ion@acme.ro"), isNull(), eq(false));
    }

    @Test
    void backfillsRepresentativeOntoAnExistingCompany() {
        Company existing = mock(Company.class);
        UUID cid = UUID.randomUUID();
        when(existing.getId()).thenReturn(cid);
        when(companies.create(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new ConflictException("A company with CUI RO12345678 already exists"));
        when(companies.findByCui("RO12345678")).thenReturn(java.util.Optional.of(existing));

        var res = svc.importFile(csv("""
                name;cui;residence;vat;tax_regime;rep_name;rep_email;rep_phone
                ACME SRL;RO12345678;Cluj;platitor;micro;Ion Pop;ion@acme.ro;712345678
                """));

        assertThat(res.created()).isZero();
        assertThat(res.skipped()).isEqualTo(1);           // company not re-created
        verify(reps).inviteRepresentative(eq(cid), eq("Ion Pop"), eq("ion@acme.ro"), eq("0712345678"), eq(false));
        assertThat(res.rows()).anyMatch(x -> x.status() == Status.SKIPPED && x.message().contains("representative added"));
    }

    @Test
    void reportsInvalidCuiAndSkipsDuplicates() {
        Company c = mock(Company.class);
        when(c.getId()).thenReturn(UUID.randomUUID());
        when(companies.create(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new ConflictException("A company with CUI RO12345678 already exists"));

        var res = svc.importFile(csv("""
                name;cui;residence;vat;tax_regime
                BadCui SRL;XYZ;Cluj;platitor;micro
                Dup SRL;RO12345678;Cluj;neplatitor;profit
                """));

        assertThat(res.total()).isEqualTo(2);
        assertThat(res.invalid()).isEqualTo(1);  // XYZ fails the CUI pattern before create
        assertThat(res.skipped()).isEqualTo(1);  // valid CUI, but create reports a duplicate
        assertThat(res.created()).isZero();
        assertThat(res.rows()).anyMatch(r -> r.status() == Status.INVALID && r.message().contains("CUI"));
    }

    @Test
    void rejectsMissingRequiredColumns() {
        assertThatThrownBy(() -> svc.importFile(csv("name;cui\nX;RO12\n")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("residence");
    }

    @Test
    void autoDetectsCommaDelimiterAndCreatesWithoutARep() {
        Company c = mock(Company.class);
        when(c.getId()).thenReturn(UUID.randomUUID());
        when(companies.create(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(c);

        var res = svc.importFile(csv("""
                name,cui,residence,vat,tax_regime,has_employees
                Beta SRL,18547290,Bucuresti,neplatitor,profit,nu
                """));

        assertThat(res.created()).isEqualTo(1);
        verify(companies).create(eq("Beta SRL"), eq("18547290"), isNull(), eq("Bucuresti"),
                eq("NON_VAT_PAYER"), isNull(), eq("PROFIT"), eq(false), isNull());
        verify(reps, org.mockito.Mockito.never())
                .inviteRepresentative(any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void importsBothRepresentativesWhenTheSecondSlotIsFilled() {
        Company c = mock(Company.class);
        UUID cid = UUID.randomUUID();
        when(c.getId()).thenReturn(cid);
        when(companies.create(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(c);

        var res = svc.importFile(csv("""
                name;cui;residence;vat;tax_regime;rep_name;rep_email;rep_phone;sec_rep_name;sec_rep_email;sec_rep_phone
                ACME SRL;RO12345678;Cluj;platitor;micro;Ion Pop;ion@acme.ro;0712345678;Maria Ion;maria@acme.ro;722333444
                """));

        assertThat(res.created()).isEqualTo(1);
        verify(reps).inviteRepresentative(eq(cid), eq("Ion Pop"), eq("ion@acme.ro"), eq("0712345678"), eq(false));
        // The second slot goes through the same normalization — bare 9-digit phone becomes national form.
        verify(reps).inviteRepresentative(eq(cid), eq("Maria Ion"), eq("maria@acme.ro"), eq("0722333444"), eq(false));
        // Nothing noteworthy happened, so the row stays clean in the report.
        assertThat(res.rows().get(0).message()).isNull();
    }

    @Test
    void ignoresBlankSecondRepresentativeColumns() {
        Company c = mock(Company.class);
        UUID cid = UUID.randomUUID();
        when(c.getId()).thenReturn(cid);
        when(companies.create(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(c);

        var res = svc.importFile(csv("""
                name;cui;residence;vat;tax_regime;rep_name;rep_email;rep_phone;sec_rep_name;sec_rep_email;sec_rep_phone
                ACME SRL;RO12345678;Cluj;platitor;micro;Ion Pop;ion@acme.ro;0712345678;;;
                """));

        assertThat(res.created()).isEqualTo(1);
        verify(reps).inviteRepresentative(eq(cid), eq("Ion Pop"), eq("ion@acme.ro"), eq("0712345678"), eq(false));
        verify(reps, org.mockito.Mockito.times(1)).inviteRepresentative(any(), any(), any(), any(),
                org.mockito.ArgumentMatchers.anyBoolean());
        assertThat(res.rows().get(0).message()).isNull();
    }

    @Test
    void keepsTheFirstRepresentativeWhenTheSecondIsInvalid() {
        Company c = mock(Company.class);
        UUID cid = UUID.randomUUID();
        when(c.getId()).thenReturn(cid);
        when(companies.create(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(c);

        var res = svc.importFile(csv("""
                name;cui;residence;vat;tax_regime;rep_name;rep_email;rep_phone;sec_rep_name;sec_rep_email;sec_rep_phone
                ACME SRL;RO12345678;Cluj;platitor;micro;Ion Pop;ion@acme.ro;0712345678;Maria Ion;not-an-email;0722333444
                """));

        assertThat(res.created()).isEqualTo(1);
        verify(reps).inviteRepresentative(eq(cid), eq("Ion Pop"), eq("ion@acme.ro"), eq("0712345678"), eq(false));
        verify(reps, org.mockito.Mockito.times(1)).inviteRepresentative(any(), any(), any(), any(),
                org.mockito.ArgumentMatchers.anyBoolean());
        assertThat(res.rows().get(0).message()).contains("second representative skipped");
    }

    @Test
    void backfillsASecondRepresentativeOntoAnExistingCompany() {
        Company existing = mock(Company.class);
        UUID cid = UUID.randomUUID();
        when(existing.getId()).thenReturn(cid);
        when(companies.create(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new ConflictException("A company with CUI RO12345678 already exists"));
        when(companies.findByCui("RO12345678")).thenReturn(java.util.Optional.of(existing));

        // Only the second slot is filled: the company exists and already has its primary representative.
        var res = svc.importFile(csv("""
                name;cui;residence;vat;tax_regime;rep_name;rep_email;rep_phone;sec_rep_name;sec_rep_email;sec_rep_phone
                ACME SRL;RO12345678;Cluj;platitor;micro;;;;Maria Ion;maria@acme.ro;0722333444
                """));

        assertThat(res.created()).isZero();
        assertThat(res.skipped()).isEqualTo(1);
        verify(reps).inviteRepresentative(eq(cid), eq("Maria Ion"), eq("maria@acme.ro"), eq("0722333444"), eq(false));
        assertThat(res.rows()).anyMatch(x -> x.status() == Status.SKIPPED
                && x.message().contains("second representative added"));
    }

    @Test
    void importsAnXlsxUploadAndReadsNumericCuiAndPhoneCellsAsText() throws IOException {
        Company c = mock(Company.class);
        UUID cid = UUID.randomUUID();
        when(c.getId()).thenReturn(cid);
        when(companies.create(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(c);

        // CUI and phone as NUMBERS, the way Excel stores them when typed without a leading apostrophe.
        var res = svc.importFile(xlsx(
                XLSX_HEADER,
                new Object[] {"ACME SRL", 18547290, "Cluj", "platitor", "micro", "da",
                    "Ion Pop", "ion@acme.ro", 712345678, "", "", ""}));

        assertThat(res.created()).isEqualTo(1);
        verify(companies).create(eq("ACME SRL"), eq("18547290"), isNull(), eq("Cluj"),
                eq("VAT_PAYER"), isNull(), eq("MICRO"), eq(true), isNull());
        verify(reps).inviteRepresentative(eq(cid), eq("Ion Pop"), eq("ion@acme.ro"), eq("0712345678"), eq(false));
    }

    @Test
    void importsBothRepresentativesFromAnXlsx() throws IOException {
        Company c = mock(Company.class);
        UUID cid = UUID.randomUUID();
        when(c.getId()).thenReturn(cid);
        when(companies.create(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(c);

        var res = svc.importFile(xlsx(
                XLSX_HEADER,
                new Object[] {"ACME SRL", "RO12345678", "Cluj", "platitor", "micro", "da",
                    "Ion Pop", "ion@acme.ro", "0712345678", "Maria Ion", "maria@acme.ro", "0722333444"}));

        assertThat(res.created()).isEqualTo(1);
        verify(reps).inviteRepresentative(eq(cid), eq("Ion Pop"), eq("ion@acme.ro"), eq("0712345678"), eq(false));
        verify(reps).inviteRepresentative(eq(cid), eq("Maria Ion"), eq("maria@acme.ro"), eq("0722333444"), eq(false));
    }

    @Test
    void skipsEmptySpreadsheetRowsAndKeepsTheRowNumberExcelShows() throws IOException {
        Company c = mock(Company.class);
        when(c.getId()).thenReturn(UUID.randomUUID());
        when(companies.create(any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(c);

        // Header, a gap, then the only company — the gap must not shift the reported row number.
        var res = svc.importFile(xlsx(
                XLSX_HEADER,
                null,
                new Object[] {"ACME SRL", "RO12345678", "Cluj", "platitor", "micro", "nu", "", "", "", "", "", ""}));

        assertThat(res.total()).isEqualTo(1);
        assertThat(res.created()).isEqualTo(1);
        assertThat(res.rows().get(0).line()).isEqualTo(2);
    }

    @Test
    void rejectsMissingRequiredColumnsInAnXlsxToo() throws IOException {
        assertThatThrownBy(() -> svc.importFile(xlsx(
                new Object[] {"name", "cui"},
                new Object[] {"ACME SRL", "RO12345678"})))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("residence");
    }

    @Test
    void reportsAZipThatIsNotAWorkbookAsABadUpload() {
        // Starts with the zip magic, so it is routed to the spreadsheet reader, but POI cannot open it.
        assertThatThrownBy(() -> svc.importFile(csv("PK\u0003\u0004 definitely not a workbook")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("spreadsheet");
    }
}
