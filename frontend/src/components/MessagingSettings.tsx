import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useLocation } from "react-router-dom";
import {
  messagingApi,
  type EmailProvider,
  type MetaWhatsAppTemplate,
  type UpdateEmailInput,
  type WhatsAppMode,
  type WhatsAppProvider,
  type WhatsAppTemplate,
  type WhatsAppTemplateKind,
  type WhatsAppTemplateLanguage,
  type WhatsAppTemplateSourceKind,
  type WhatsAppTemplateStatus,
} from "../api/messaging";
import { ApiError } from "../lib/apiClient";
import { Field } from "./Field";

const errStyle: React.CSSProperties = { color: "#dc2626", marginTop: 8 };
const okStyle: React.CSSProperties = { color: "#059669", marginTop: 8 };
const hint: React.CSSProperties = { color: "var(--text-muted)", fontSize: 13, marginTop: 0 };

/** Per-tenant email (SMTP) provider config, with a synchronous "send test" action. */
export function EmailProviderSection() {
  const { t } = useTranslation();
  const qc = useQueryClient();
  const { data, isLoading } = useQuery({ queryKey: ["messaging", "email"], queryFn: messagingApi.getEmail });

  // Local form state — seeded from server data, `undefined` means "unchanged / show server value".
  const [form, setForm] = useState<Partial<UpdateEmailInput>>({});
  const [password, setPassword] = useState<string>(""); // blank = keep stored
  const [testTo, setTestTo] = useState<string>("");
  const [msg, setMsg] = useState<{ ok?: string; err?: string }>({});

  const val = <K extends keyof EmailProvider>(k: K): EmailProvider[K] | undefined =>
    (form as Record<string, unknown>)[k] !== undefined
      ? ((form as Record<string, unknown>)[k] as EmailProvider[K])
      : data?.[k];

  const save = useMutation({
    mutationFn: () =>
      messagingApi.updateEmail({
        enabled: Boolean(val("enabled")),
        fromEmail: (val("fromEmail") as string | null) || null,
        fromName: (val("fromName") as string | null) || null,
        smtpHost: (val("smtpHost") as string | null) || null,
        smtpPort: (val("smtpPort") as number | null) ?? null,
        smtpUsername: (val("smtpUsername") as string | null) || null,
        smtpPassword: password === "" ? undefined : password, // undefined = keep stored
      }),
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: ["messaging", "email"] });
      setForm({});
      setPassword("");
      setMsg({ ok: t("common.save") });
    },
    onError: (e) => setMsg({ err: e instanceof ApiError ? e.message : "Failed" }),
  });

  const sendTest = useMutation({
    mutationFn: () => messagingApi.testEmail(testTo),
    onSuccess: () => setMsg({ ok: t("settings.msg.testSent") }),
    onError: (e) => setMsg({ err: e instanceof ApiError ? e.message : "Failed" }),
  });

  if (isLoading) return <div className="card"><p>{t("common.loading")}</p></div>;

  return (
    <div className="card">
      <h2 style={{ marginTop: 0 }}>{t("settings.msg.emailTitle")}</h2>
      <p style={hint}>{t("settings.msg.emailDesc")}</p>
      <form
        onSubmit={(e) => { e.preventDefault(); setMsg({}); save.mutate(); }}
        style={{ display: "grid", gap: 12, maxWidth: 520 }}
      >
        <label style={{ display: "flex", alignItems: "center", gap: 8 }}>
          <input type="checkbox" checked={Boolean(val("enabled"))}
            onChange={(e) => setForm((f) => ({ ...f, enabled: e.target.checked }))} />
          {t("settings.msg.enabled")}
        </label>
        <Field label={t("settings.msg.fromEmail")}>
          <input type="email" value={(val("fromEmail") as string | null) ?? ""}
            onChange={(e) => setForm((f) => ({ ...f, fromEmail: e.target.value }))} />
        </Field>
        <Field label={t("settings.msg.fromName")}>
          <input type="text" value={(val("fromName") as string | null) ?? ""}
            onChange={(e) => setForm((f) => ({ ...f, fromName: e.target.value }))} />
        </Field>
        <div style={{ display: "flex", gap: 12 }}>
          <Field label={t("settings.msg.smtpHost")}>
            <input type="text" placeholder="smtp.resend.com" value={(val("smtpHost") as string | null) ?? ""}
              onChange={(e) => setForm((f) => ({ ...f, smtpHost: e.target.value }))} />
          </Field>
          <Field label={t("settings.msg.smtpPort")}>
            <input type="number" min={1} max={65535} style={{ width: 90 }}
              value={(val("smtpPort") as number | null) ?? ""}
              onChange={(e) => setForm((f) => ({ ...f, smtpPort: e.target.value ? Number(e.target.value) : null }))} />
          </Field>
        </div>
        <Field label={t("settings.msg.smtpUsername")}>
          <input type="text" autoComplete="off" value={(val("smtpUsername") as string | null) ?? ""}
            onChange={(e) => setForm((f) => ({ ...f, smtpUsername: e.target.value }))} />
        </Field>
        <Field label={t("settings.msg.smtpPassword")}>
          <input type="password" autoComplete="new-password"
            placeholder={data?.hasPassword ? t("settings.msg.secretStored") : ""}
            value={password} onChange={(e) => setPassword(e.target.value)} />
        </Field>
        <p style={hint}>{t("settings.msg.secretKeep")}</p>
        <div>
          <button className="primary" type="submit" disabled={save.isPending}>
            {save.isPending ? "…" : t("common.save")}
          </button>
        </div>
      </form>

      <div style={{ display: "flex", alignItems: "flex-end", gap: 12, marginTop: 16, flexWrap: "wrap" }}>
        <Field label={t("settings.msg.testTo")}>
          <input type="email" value={testTo} onChange={(e) => setTestTo(e.target.value)} style={{ minWidth: 240 }} />
        </Field>
        <button type="button" disabled={sendTest.isPending || !testTo}
          onClick={() => { setMsg({}); sendTest.mutate(); }} style={{ marginBottom: 10 }}>
          {sendTest.isPending ? "…" : t("settings.msg.testEmail")}
        </button>
      </div>

      {msg.err && <p style={errStyle}>{msg.err}</p>}
      {msg.ok && <p style={okStyle}>{msg.ok}</p>}
    </div>
  );
}

/** Per-tenant WhatsApp provider config (Twilio credentials or manual click-to-chat). */
export function WhatsAppProviderSection() {
  const { t } = useTranslation();
  const location = useLocation();
  const qc = useQueryClient();
  const { data, isLoading } = useQuery({ queryKey: ["messaging", "whatsapp"], queryFn: messagingApi.getWhatsApp });

  const [form, setForm] = useState<Partial<WhatsAppProvider>>({});
  const [token, setToken] = useState<string>(""); // blank = keep stored
  const [msg, setMsg] = useState<{ ok?: string; err?: string }>({});

  const mode = (form.mode ?? data?.mode ?? "OFF") as WhatsAppMode;
  const sid = form.accountSid !== undefined ? form.accountSid : data?.accountSid ?? "";
  const fromNumber = form.fromNumber !== undefined ? form.fromNumber : data?.fromNumber ?? "";

  const save = useMutation({
    mutationFn: () =>
      messagingApi.updateWhatsApp({
        mode,
        accountSid: sid || null,
        authToken: token === "" ? undefined : token,
        fromNumber: fromNumber || null,
      }),
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: ["messaging", "whatsapp"] });
      setForm({});
      setToken("");
      setMsg({ ok: t("common.save") });
    },
    onError: (e) => setMsg({ err: e instanceof ApiError ? e.message : "Failed" }),
  });

  const startMeta = useMutation({
    mutationFn: messagingApi.startMetaOnboarding,
    onSuccess: ({ authorizationUrl }) => {
      window.location.assign(authorizationUrl);
    },
    onError: (e) => setMsg({ err: e instanceof ApiError ? e.message : t("common.error") }),
  });

  const testMeta = useMutation({
    mutationFn: messagingApi.testWhatsApp,
    onSuccess: () => setMsg({ ok: t("settings.msg.whatsappConfigValid") }),
    onError: (e) => setMsg({ err: e instanceof ApiError ? e.message : t("common.error") }),
  });

  const disconnectMeta = useMutation({
    mutationFn: messagingApi.disconnectMetaWhatsApp,
    onSuccess: () => {
      setForm({});
      // Provider settings, template lists and the WhatsApp gates elsewhere in the app (read from /me).
      void qc.invalidateQueries({ queryKey: ["messaging"] });
      void qc.invalidateQueries({ queryKey: ["me"] });
      setMsg({ ok: t("settings.msg.metaDisconnected") });
    },
    onError: (e) => setMsg({ err: e instanceof ApiError ? e.message : t("common.error") }),
  });

  if (isLoading) return <div className="card"><p>{t("common.loading")}</p></div>;
  const twilio = mode === "TWILIO";
  const meta = mode === "META_CLOUD_API";
  const connected = data?.mode === "META_CLOUD_API" && data.hasMetaToken;
  const connectedFromCallback = new URLSearchParams(location.search).get("whatsapp") === "connected";

  return (
    <div className="card">
      <h2 style={{ marginTop: 0 }}>{t("settings.msg.whatsappTitle")}</h2>
      <p style={hint}>{t("settings.msg.whatsappDesc")}</p>
      <form
        onSubmit={(e) => { e.preventDefault(); setMsg({}); save.mutate(); }}
        style={{ display: "grid", gap: 12, maxWidth: 520 }}
      >
        <Field label={t("settings.msg.mode")}>
          <select value={mode} onChange={(e) => setForm((f) => ({ ...f, mode: e.target.value as WhatsAppMode }))}>
            <option value="OFF">{t("settings.msg.modeOff")}</option>
            <option value="TWILIO">{t("settings.msg.modeTwilio")}</option>
            <option value="META_CLOUD_API">{t("settings.msg.modeMeta")}</option>
            <option value="CLICK_TO_CHAT">{t("settings.msg.modeClickToChat")}</option>
          </select>
        </Field>
        {twilio && (
          <>
            <Field label={t("settings.msg.accountSid")}>
              <input type="text" autoComplete="off" value={sid ?? ""}
                onChange={(e) => setForm((f) => ({ ...f, accountSid: e.target.value }))} />
            </Field>
            <Field label={t("settings.msg.authToken")}>
              <input type="password" autoComplete="new-password"
                placeholder={data?.hasToken ? t("settings.msg.secretStored") : ""}
                value={token} onChange={(e) => setToken(e.target.value)} />
            </Field>
            <p style={hint}>{t("settings.msg.secretKeep")}</p>
            <Field label={t("settings.msg.fromNumber")}>
              <input type="text" placeholder="+14155238886" value={fromNumber ?? ""}
                onChange={(e) => setForm((f) => ({ ...f, fromNumber: e.target.value }))} />
            </Field>
          </>
        )}
        {meta && (
          <div style={{ display: "grid", gap: 8, padding: 12, border: "1px solid var(--border)", borderRadius: 8 }}>
            <strong>{connected ? t("settings.msg.metaConnected") : t("settings.msg.metaNotConnected")}</strong>
            <p style={hint}>{t("settings.msg.metaHelp")}</p>
            <button type="button" className="primary" disabled={startMeta.isPending}
              onClick={() => { setMsg({}); startMeta.mutate(); }}>
              {startMeta.isPending ? "…" : connected ? t("settings.msg.metaReconnect") : t("settings.msg.metaConnect")}
            </button>
            {connected && (
              <button type="button" disabled={testMeta.isPending}
                onClick={() => { setMsg({}); testMeta.mutate(); }}>
                {testMeta.isPending ? "…" : t("settings.msg.testWhatsapp")}
              </button>
            )}
            {connected && (
              <button type="button" style={{ color: "var(--danger-fg)", borderColor: "var(--danger-bd)" }}
                disabled={disconnectMeta.isPending}
                onClick={() => {
                  setMsg({});
                  if (window.confirm(t("settings.msg.metaDisconnectConfirm"))) disconnectMeta.mutate();
                }}>
                {disconnectMeta.isPending ? "…" : t("settings.msg.metaDisconnect")}
              </button>
            )}
          </div>
        )}
        {!meta && <div>
          <button className="primary" type="submit" disabled={save.isPending}>
            {save.isPending ? "…" : t("common.save")}
          </button>
        </div>}
      </form>
      {connectedFromCallback && connected && <p style={okStyle}>{t("settings.msg.metaConnected")}</p>}
      {msg.err && <p style={errStyle}>{msg.err}</p>}
      {msg.ok && <p style={okStyle}>{msg.ok}</p>}
    </div>
  );
}

const TEMPLATE_KINDS: WhatsAppTemplateKind[] = ["TAX", "PAYROLL", "REPORT", "DOCUMENT_REMINDER"];
const TEMPLATE_LANGUAGES: WhatsAppTemplateLanguage[] = ["ro_RO", "en_US"];
const TEMPLATE_STATUSES: WhatsAppTemplateStatus[] = ["APPROVED", "PENDING", "DISABLED"];

/** Distinct {{n}} positions in a Meta body — how many variable names the mapping must declare. */
function metaVariableCount(body: string | null): number {
  return new Set([...(body ?? "").matchAll(/\{\{\s*([1-9][0-9]*)\s*\}\}/g)].map((m) => m[1])).size;
}
const emptyTemplate = { kind: "TAX" as WhatsAppTemplateKind, language: "ro_RO" as WhatsAppTemplateLanguage,
  metaTemplateName: "", status: "PENDING" as WhatsAppTemplateStatus };

/**
 * Registers which Meta-approved template each module sends (one per kind + language). Only APPROVED rows
 * are used; the name must match WhatsApp Manager exactly. Shown only for the Meta Cloud API provider.
 */
export function WhatsAppTemplatesSection() {
  const { t } = useTranslation();
  const qc = useQueryClient();
  const provider = useQuery({ queryKey: ["messaging", "whatsapp"], queryFn: messagingApi.getWhatsApp });
  const isMeta = provider.data?.mode === "META_CLOUD_API";
  const list = useQuery({
    queryKey: ["messaging", "whatsapp-templates"],
    queryFn: messagingApi.listWhatsAppTemplates,
    enabled: isMeta,
  });
  const metaList = useQuery({
    queryKey: ["messaging", "whatsapp-meta-templates"],
    queryFn: messagingApi.listMetaWhatsAppTemplates,
    enabled: isMeta && Boolean(provider.data?.hasMetaToken),
    retry: false,
  });
  const [form, setForm] = useState(emptyTemplate);
  const [msg, setMsg] = useState<{ ok?: string; err?: string }>({});
  /** Ordered placeholder names filling {{1}}, {{2}}… — loaded from the mapping, never silently cleared. */
  const [variables, setVariables] = useState("");
  const [reminderSourceKind, setReminderSourceKind] = useState<string>("REMINDER_DOCS_MISSING");
  const whatsappSourceKind: WhatsAppTemplateSourceKind = form.kind === "DOCUMENT_REMINDER"
    ? reminderSourceKind as WhatsAppTemplateSourceKind
    : form.kind;
  const refresh = () => qc.invalidateQueries({ queryKey: ["messaging", "whatsapp-templates"] });
  const refreshMeta = () => qc.invalidateQueries({ queryKey: ["messaging", "whatsapp-meta-templates"] });
  const fail = (e: unknown) => setMsg({ err: e instanceof ApiError ? e.message : t("common.error") });

  const save = useMutation({
    mutationFn: () => messagingApi.saveWhatsAppTemplate({ ...form, metaTemplateName: form.metaTemplateName.trim(),
      category: "UTILITY",
      sourceKind: whatsappSourceKind,
      // Always explicit: "" clears, a list replaces — the server keeps the stored list only when omitted.
      variableSchema: variables.split(",").map((v) => v.trim()).filter(Boolean).join(",") }),
    onSuccess: () => { void refresh(); setForm(emptyTemplate); setVariables(""); setMsg({ ok: t("common.save") }); },
    onError: fail,
  });
  const remove = useMutation({
    mutationFn: messagingApi.deleteWhatsAppTemplate,
    onSuccess: () => { void refresh(); setMsg({}); },
    onError: fail,
  });
  const deleteMeta = useMutation({
    mutationFn: messagingApi.deleteMetaWhatsAppTemplate,
    onSuccess: () => { void refreshMeta(); setMsg({ ok: t("settings.tpl.metaDeleted") }); },
    onError: fail,
  });
  if (!isMeta) return null;
  const templates = list.data ?? [];
  const metaTemplates = metaList.data;
  const edit = (x: WhatsAppTemplate) => {
    setMsg({});
    setVariables(x.variableSchema ?? "");
    if (x.kind === "DOCUMENT_REMINDER") setReminderSourceKind(x.sourceKind);
    setForm({ kind: x.kind, language: x.language, metaTemplateName: x.metaTemplateName, status: x.status });
  };
  /**
   * Selecting a Meta template takes its status from Meta (an APPROVED template must be saved APPROVED, or
   * sends ignore it) and keeps the variable names already stored for that template, if any.
   */
  const selectTemplate = (name: string, language: WhatsAppTemplateLanguage) => {
    const live = (metaTemplates ?? []).find((m) => m.name === name && m.appLanguage === language);
    const stored = templates.find((x) => x.kind === form.kind && x.sourceKind === whatsappSourceKind
      && x.language === language && x.metaTemplateName === name);
    setMsg({});
    setForm((f) => ({ ...f, language, metaTemplateName: name,
      status: live ? (live.status === "APPROVED" ? "APPROVED" : "PENDING") : f.status }));
    setVariables(stored?.variableSchema ?? (live && metaVariableCount(live.body) === 0 ? "" : variables));
  };
  const pickMeta = (m: MetaWhatsAppTemplate) => {
    if (m.appLanguage) selectTemplate(m.name, m.appLanguage);
  };
  const selectedMeta = (metaTemplates ?? []).find(
    (m) => m.name === form.metaTemplateName && m.appLanguage === form.language);
  const declaredCount = variables.split(",").map((v) => v.trim()).filter(Boolean).length;
  const expectedCount = selectedMeta ? metaVariableCount(selectedMeta.body) : null;
  /** Why Meta would reject a registered template, judged against the live list; null if it looks sendable. */
  const metaProblem = (x: WhatsAppTemplate): string | null => {
    if (!metaTemplates || x.status !== "APPROVED") return null;
    const match = metaTemplates.find((m) => m.name === x.metaTemplateName && m.appLanguage === x.language);
    if (!match) return t("settings.tpl.metaMissing");
    return match.status === "APPROVED" ? null : t("settings.tpl.metaNotApproved");
  };

  return (
    <div className="card">
      <h2 style={{ marginTop: 0 }}>{t("settings.tpl.title")}</h2>
      <p style={hint}>{t("settings.tpl.desc")}</p>

      {list.isLoading && <p>{t("common.loading")}</p>}
      {!list.isLoading && templates.length === 0 && <p style={hint}>{t("settings.tpl.none")}</p>}
      {templates.length > 0 && (
        <table style={{ width: "100%", maxWidth: 720, borderCollapse: "collapse", fontSize: 13, marginBottom: 16 }}>
          <thead>
            <tr style={{ textAlign: "left", color: "var(--text-muted)", fontSize: 11, textTransform: "uppercase" }}>
              <th style={cell}>{t("settings.tpl.colKind")}</th>
              <th style={cell}>{t("settings.tpl.sourceKind")}</th>
              <th style={cell}>{t("settings.tpl.language")}</th>
              <th style={cell}>{t("settings.tpl.name")}</th>
              <th style={cell}>{t("settings.tpl.colStatus")}</th>
              <th style={cell} />
            </tr>
          </thead>
          <tbody>
            {templates.map((x) => (
              <tr key={x.id} style={{ borderTop: "1px solid var(--hair)" }}>
                <td style={cell}>{t(`settings.tpl.kind.${x.kind}`)}</td>
                <td style={cell} className="mono">
                  {x.kind === "DOCUMENT_REMINDER"
                    ? t(`settings.tpl.reminder.${x.sourceKind}`)
                    : t(`settings.tpl.kind.${x.sourceKind}`)}
                </td>
                <td style={cell} className="mono">{x.language}</td>
                <td style={cell}>
                  <span className="mono">{x.metaTemplateName}</span>
                  {metaProblem(x) && (
                    <div style={{ color: "#dc2626", fontSize: 12 }}>⚠ {metaProblem(x)}</div>
                  )}
                </td>
                <td style={cell}>
                  <span className={`pill round ${x.status === "APPROVED" ? "ok" : x.status === "PENDING" ? "info" : "danger"}`}>
                    {t(`settings.tpl.status.${x.status}`)}
                  </span>
                </td>
                <td style={{ ...cell, textAlign: "right", whiteSpace: "nowrap" }}>
                  <button type="button" onClick={() => edit(x)}>{t("common.edit")}</button>{" "}
                  <button type="button" disabled={remove.isPending}
                    onClick={() => { if (window.confirm(t("settings.tpl.confirmDelete"))) remove.mutate(x.id); }}>
                    {t("settings.tpl.delete")}
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}

      <form onSubmit={(e) => { e.preventDefault(); setMsg({}); save.mutate(); }}
        style={{ display: "grid", gap: 12, maxWidth: 520 }}>
        <div style={{ display: "flex", gap: 12, flexWrap: "wrap" }}>
          <Field label={t("settings.tpl.colKind")}>
            <select value={form.kind} onChange={(e) => setForm((f) => ({ ...f, kind: e.target.value as WhatsAppTemplateKind }))}>
              {TEMPLATE_KINDS.map((k) => <option key={k} value={k}>{t(`settings.tpl.kind.${k}`)}</option>)}
            </select>
          </Field>
          <Field label={t("settings.tpl.language")}>
            <select value={form.language}
              onChange={(e) => setForm((f) => ({ ...f, language: e.target.value as WhatsAppTemplateLanguage }))}>
              {TEMPLATE_LANGUAGES.map((l) => <option key={l} value={l}>{t(`settings.tpl.lang.${l}`)}</option>)}
            </select>
          </Field>
          {form.kind === "DOCUMENT_REMINDER" && (
            <Field label={t("settings.tpl.sourceKind")}>
              <select value={reminderSourceKind} onChange={(e) => setReminderSourceKind(e.target.value)}>
                {["REMINDER_NOTHING_RECEIVED", "REMINDER_DOCS_MISSING", "REMINDER_DOCS_ONLY"].map((k) => (
                  <option key={k} value={k}>{t(`settings.tpl.reminder.${k}`)}</option>
                ))}
              </select>
            </Field>
          )}
        </div>
        <Field label={t("settings.tpl.name")}>
          <select required value={form.metaTemplateName}
            onChange={(e) => selectTemplate(e.target.value, form.language)}>
            <option value="">{t("settings.tpl.metaSelectPlaceholder")}</option>
            {(metaTemplates ?? [])
              .filter((m) => m.appLanguage === form.language)
              .map((m) => (
                <option key={m.name} value={m.name}>
                  {m.name} — {m.status}
                </option>
              ))}
            {form.metaTemplateName && !(metaTemplates ?? []).some(
              (m) => m.name === form.metaTemplateName && m.appLanguage === form.language,
            ) && <option value={form.metaTemplateName}>{form.metaTemplateName}</option>}
          </select>
        </Field>
        <p style={hint}>{t("settings.tpl.nameHint")}</p>
        <Field label={t("settings.tpl.variables")}>
          <input value={variables} onChange={(e) => setVariables(e.target.value)}
            placeholder="companyName, month" aria-describedby="tpl-variables-hint" />
        </Field>
        <p id="tpl-variables-hint" style={hint}>
          {t("settings.tpl.variablesHint")}
          {expectedCount !== null && ` ${t("settings.tpl.variablesExpected", { n: expectedCount })}`}
        </p>
        {expectedCount !== null && expectedCount !== declaredCount && (
          <p role="alert" style={errStyle}>
            {t("settings.tpl.variablesMismatch", { expected: expectedCount, declared: declaredCount })}
          </p>
        )}
        <Field label={t("settings.tpl.colStatus")}>
          <select value={form.status}
            onChange={(e) => setForm((f) => ({ ...f, status: e.target.value as WhatsAppTemplateStatus }))}>
            {TEMPLATE_STATUSES.map((st) => <option key={st} value={st}>{t(`settings.tpl.status.${st}`)}</option>)}
          </select>
        </Field>
        <div style={{ display: "flex", gap: 8 }}>
          <button className="primary" type="submit" disabled={save.isPending || !form.metaTemplateName.trim()}>
            {save.isPending ? "…" : t("common.save")}
          </button>
          {form !== emptyTemplate && (
            <button type="button" onClick={() => { setForm(emptyTemplate); setVariables(""); setMsg({}); }}>
              {t("common.cancel")}
            </button>
          )}
        </div>
      </form>
      {msg.err && <p style={errStyle}>{msg.err}</p>}
      {msg.ok && <p style={okStyle}>{msg.ok}</p>}

      {provider.data?.hasMetaToken && (
        <details style={{ marginTop: 24 }}>
          <summary style={{ cursor: "pointer", fontWeight: 600 }}>
            {t("settings.tpl.metaTitle")}
          </summary>
          <div style={{ marginTop: 12 }}>
            <div style={{ display: "flex", alignItems: "center", gap: 12, flexWrap: "wrap" }}>
            <button type="button" disabled={metaList.isFetching} onClick={() => void metaList.refetch()}>
              {metaList.isFetching ? "…" : t("settings.tpl.metaReload")}
            </button>
            </div>
          <p style={hint}>{t("settings.tpl.metaDesc")}</p>
          {metaList.isLoading && <p>{t("common.loading")}</p>}
          {metaList.isError && (
            <p style={errStyle}>{metaList.error instanceof ApiError ? metaList.error.message : t("common.error")}</p>
          )}
          {metaTemplates && metaTemplates.length === 0 && <p style={hint}>{t("settings.tpl.metaNone")}</p>}
          {metaTemplates && metaTemplates.length > 0 && (
            <table style={{ width: "100%", borderCollapse: "collapse", fontSize: 13 }}>
              <thead>
                <tr style={{ textAlign: "left", color: "var(--text-muted)", fontSize: 11, textTransform: "uppercase" }}>
                  <th style={cell}>{t("settings.tpl.name")}</th>
                  <th style={cell}>{t("settings.tpl.language")}</th>
                  <th style={cell}>{t("settings.tpl.colStatus")}</th>
                  <th style={cell}>{t("settings.tpl.metaBody")}</th>
                  <th style={cell} />
                </tr>
              </thead>
              <tbody>
                {metaTemplates.map((m) => (
                  <tr key={`${m.name}-${m.language}`} style={{ borderTop: "1px solid var(--hair)", verticalAlign: "top" }}>
                    <td style={cell} className="mono">{m.name}</td>
                    <td style={cell}>
                      <span className="mono">{m.language}</span>
                      {!m.appLanguage && (
                        <div style={{ color: "var(--text-muted)", fontSize: 12 }}>{t("settings.tpl.metaUnsupported")}</div>
                      )}
                    </td>
                    <td style={cell}>
                      <span className={`pill round ${m.status === "APPROVED" ? "ok" : m.status === "PENDING" ? "info" : "danger"}`}>
                        {m.status}
                      </span>
                    </td>
                    <td style={{ ...cell, whiteSpace: "pre-wrap", maxWidth: 360 }}>{m.body ?? "—"}</td>
                    <td style={{ ...cell, textAlign: "right" }}>
                      <button type="button" disabled={!m.appLanguage} onClick={() => pickMeta(m)}>
                        {t("settings.tpl.metaUse")}
                      </button>
                      {" "}
                      <button type="button" disabled={deleteMeta.isPending}
                        onClick={() => {
                          if (window.confirm(t("settings.tpl.metaConfirmDelete"))) deleteMeta.mutate(m.name);
                        }}>
                        {t("settings.tpl.delete")}
                      </button>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
          </div>
        </details>
      )}
    </div>
  );
}

const cell: React.CSSProperties = { padding: "7px 8px 7px 0" };
