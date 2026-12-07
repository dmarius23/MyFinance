import { useTranslation } from "react-i18next";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError } from "../lib/apiClient";
import { settingsApi } from "../api/settings";

/**
 * Which month a document imported from Gmail (Google Pub/Sub) is filed under: the document's own date
 * (invoice date) or the month before the email arrived. Lives in the Gmail section because it only
 * affects documents that arrive by email.
 */
export function GmailInvoicePeriodSetting() {
  const { t } = useTranslation();
  const qc = useQueryClient();
  const settings = useQuery({ queryKey: ["settings"], queryFn: settingsApi.get });
  const mode = settings.data?.invoicePeriodMode ?? "INVOICE_DATE";
  const save = useMutation({
    mutationFn: (value: typeof mode) => settingsApi.updateInvoicePeriodMode(value),
    onSuccess: (updated) => qc.setQueryData(["settings"], updated),
  });

  return (
    <section style={{ display: "grid", gap: 6, borderTop: "1px solid var(--hair)", paddingTop: 12 }}>
      <h4 style={{ margin: 0, fontSize: 14 }}>{t("settings.invoicePeriodTitle")}</h4>
      <p style={{ color: "var(--text-muted)", fontSize: 12.5, margin: 0 }}>{t("settings.invoicePeriodHint")}</p>
      {settings.isLoading ? <p style={{ margin: 0 }}>{t("common.loading")}</p> : (
        <div style={{ display: "grid", gap: 6, maxWidth: 560 }}>
          <span style={{ fontSize: 13 }}>{t("settings.invoicePeriodMode")}</span>
          <div role="group" aria-label={t("settings.invoicePeriodMode")}
            style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
            {([
              ["INVOICE_DATE", t("settings.invoicePeriodByDate")],
              ["PREVIOUS_MONTH", t("settings.invoicePeriodPreviousMonth")],
            ] as const).map(([value, label]) => {
              const active = mode === value;
              return (
                <button key={value} type="button" disabled={save.isPending}
                  aria-pressed={active} onClick={() => save.mutate(value)}
                  style={{ border: `1px solid ${active ? "var(--accent, #0f766e)" : "var(--border)"}`,
                    background: active ? "var(--accent, #0f766e)" : "var(--surface)",
                    color: active ? "#fff" : "var(--text-primary)", fontWeight: active ? 700 : 500 }}>
                  {label}
                </button>
              );
            })}
          </div>
          {save.isError && (
            <span role="alert" style={{ color: "#b91c1c", fontSize: 12.5 }}>
              {save.error instanceof ApiError ? save.error.message : t("common.error")}
            </span>
          )}
        </div>
      )}
    </section>
  );
}
