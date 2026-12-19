import { Injectable, inject } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';
import { EnumLabelService } from '../core/enum-label.service';
import { bareRole } from '../core/role-token';
import {
  AUDIT_DESCRIPTION_PATTERNS,
  AuditDescriptionPattern,
  AuditParamDomain,
} from './audit-description-patterns';
import { featureKeyTitleKey } from '../shared/feature-key-labels';

/** QA D330: the write audit's "METHOD /route" description, read as an action. */
const WRITE_DESCRIPTION = /^(POST|PUT|PATCH|DELETE)\s+\/\S*$/;
const WRITE_ACTION_KEYS: Readonly<Record<string, string>> = {
  POST: 'AUDIT.WRITE_POST',
  PUT: 'AUDIT.WRITE_PUT',
  PATCH: 'AUDIT.WRITE_PATCH',
  DELETE: 'AUDIT.WRITE_DELETE',
};
/**
 * QA D4226 (round 81): a write whose route says more than « created: entity ».
 * Mailing an invoice is a POST on the invoice, so the journal read
 * « Création : Facture » for a copy of the invoice sent outside the hospital.
 * A route listed here reads as what was done. The server-side guard
 * (WriteAuditDetailRouteLabelGuardTest) fails when a handler states details
 * on its audit row and its route is not named here.
 */
export const WRITE_ROUTE_KEYS: Readonly<Record<string, string>> = {
  'POST /billing-invoices/{id}/email': 'AUDIT.WRITE_ROUTE.INVOICE_EMAILED',
  // Review of #1411: the acknowledgement of a critical result says whether its sender, who also ordered it, gave it.
  'PUT /imaging/results/{reportId}/acknowledge-critical':
    'AUDIT.WRITE_ROUTE.IMAGING_CRITICAL_ACKNOWLEDGED',
  'POST /lab-specimens/{id}/reject': 'PORTAL.ENUM.AUDIT_EVENT_TYPE.LAB_SPECIMEN_REJECTED',
  'POST /lab-specimens/{id}/receive': 'PORTAL.ENUM.AUDIT_EVENT_TYPE.LAB_SPECIMEN_RECEIVED',
  'POST /lab-results/{id}/critical-read-back': 'AUDIT.WRITE_ROUTE.LAB_CRITICAL_READ_BACK',
  // QA D4283: a patient giving or taking back family access to their record.
  'POST /me/patient/proxies': 'AUDIT.WRITE_ROUTE.FAMILY_ACCESS_GRANTED',
  'DELETE /me/patient/proxies/{proxyId}': 'AUDIT.WRITE_ROUTE.FAMILY_ACCESS_REVOKED',
};

/** A write description without the API prefix some rows carry: « POST /api/x » reads as « POST /x ». */
function routeOf(description: string): string {
  return description.replace(/^([A-Z]+)\s+\/api\//, '$1 /');
}

/** One recipient of a mailed invoice, as the audit row keeps it (the address is masked). */
export interface AuditMailRecipient {
  recipient: string;
  /** PATIENT, GUARANTOR or OTHER. */
  recipientKind: string;
}

/**
 * QA D4226: what an audit row keeps beyond its description, read from its
 * `details` JSON for the row's detail panel.
 */
export interface AuditRowDetail {
  recipients: AuditMailRecipient[];
  reason: string | null;
  /** Whether the invoice PDF was attached; null when the row does not say. */
  attachment: boolean | null;
  /** QA D4283: who received family access (the identifier the patient typed). */
  beneficiary?: string | null;
  /** QA D4283: their relationship to the patient, a code. */
  relationship?: string | null;
  /** QA D4283: the sections of the record they may read, codes. */
  sections?: string | null;
  /**
   * Review of #1411: a critical result acknowledged (or read back) by the person who sent it, allowed because he
   * also ordered it; null when the row does not say.
   */
  selfAcknowledged?: boolean;
}

/**
 * The detail of a row, or null when it keeps none the panel can show. Only
 * the fields listed here are read: ids and anything unknown stay out.
 */
export function auditRowDetail(details: string | null | undefined): AuditRowDetail | null {
  if (!details) return null;
  let parsed: unknown;
  try {
    parsed = JSON.parse(details);
  } catch {
    return null;
  }
  if (!parsed || typeof parsed !== 'object') return null;
  const data = parsed as Record<string, unknown>;
  const recipients: AuditMailRecipient[] = [];
  if (Array.isArray(data['invoiceEmailRecipients'])) {
    for (const entry of data['invoiceEmailRecipients'] as unknown[]) {
      if (!entry || typeof entry !== 'object') continue;
      const one = entry as Record<string, unknown>;
      if (typeof one['recipient'] === 'string') {
        recipients.push({
          recipient: one['recipient'],
          recipientKind: typeof one['recipientKind'] === 'string' ? one['recipientKind'] : 'OTHER',
        });
      }
    }
  }
  const reason =
    typeof data['reason'] === 'string' && data['reason'].trim() ? data['reason'].trim() : null;
  const attachment = typeof data['attachment'] === 'boolean' ? data['attachment'] : null;
  const text = (key: string): string | null =>
    typeof data[key] === 'string' && (data[key] as string).trim()
      ? (data[key] as string).trim()
      : null;
  const beneficiary = text('beneficiary');
  const relationship = text('relationship');
  const sections = text('sections');
  const selfAcknowledged =
    typeof data['selfAcknowledged'] === 'boolean' ? data['selfAcknowledged'] : null;
  if (recipients.length === 0 && !reason && !beneficiary && selfAcknowledged === null) return null;
  const detail: AuditRowDetail = beneficiary
    ? { recipients, reason, attachment, beneficiary, relationship, sections }
    : { recipients, reason, attachment };
  // Review of #1411: present only on the rows of a critical acknowledgement or read-back.
  if (selfAcknowledged !== null) detail.selfAcknowledged = selfAcknowledged;
  return detail;
}

/** A raw enum token in free text: ROLE_PATIENT, SUBMIT_FOR_QA, PENDING_QA_REVIEW. */
const RAW_TOKEN = /\b[A-Z][A-Z0-9]*(?:_[A-Z0-9]+)+\b/g;
const CODE = /^[A-Z][A-Z0-9_]*$/;

/**
 * QA D905: before #968 a lab approval row was written in the approver's
 * language with the status as a label, not a code ("…nouveau statut Actif."),
 * so ES and EN readers saw the French word. These are the server's labels
 * (lab.definition.status.* in the three bundles), read back as their code.
 */
const LEGACY_LAB_APPROVAL_STATUS: Readonly<Record<string, string>> = {
  draft: 'DRAFT',
  brouillon: 'DRAFT',
  borrador: 'DRAFT',
  'awaiting qa review': 'PENDING_QA_REVIEW',
  'en attente de revue qualité': 'PENDING_QA_REVIEW',
  'pendiente de revisión de calidad': 'PENDING_QA_REVIEW',
  'awaiting director approval': 'PENDING_DIRECTOR_APPROVAL',
  "en attente d'approbation du directeur": 'PENDING_DIRECTOR_APPROVAL',
  'pendiente de aprobación del director': 'PENDING_DIRECTOR_APPROVAL',
  approved: 'APPROVED',
  approuvé: 'APPROVED',
  aprobado: 'APPROVED',
  active: 'ACTIVE',
  actif: 'ACTIVE',
  activo: 'ACTIVE',
  rejected: 'REJECTED',
  rejeté: 'REJECTED',
  rechazado: 'REJECTED',
  retired: 'RETIRED',
  retiré: 'RETIRED',
  retirado: 'RETIRED',
};

/** A stored lab approval status, label or code, as its code. */
function labApprovalCode(value: string): string {
  const key = value.trim().toLowerCase().replaceAll('’', "'");
  return LEGACY_LAB_APPROVAL_STATUS[key] ?? value;
}

// Match the stored description first. Shorten references only in the rendered billing text.
const BILLING_DESCRIPTION =
  /\b(?:invoice|billing|billed|consultation fee|refund|payment|claim|payer|tariff|cash session|credit note|pre-authorisation|price list|deferral|write-off|insurance)\b/i;
const INTERNAL_REFERENCE = /\b([a-f\d]{8})-[a-f\d]{4}-[a-f\d]{4}-[a-f\d]{4}-[a-f\d]{12}\b/gi;

/** The parts of an audit row its description is read from. */
export interface DescribableAuditRow {
  eventType?: string | null;
  details?: string | null;
  eventDescription?: string | null;
  entityType?: string | null;
}

/**
 * QA D774 / D894: an audit description in the reader's language, for every
 * screen that shows one (the audit log, the profile's activity). The server
 * writes them in English; {@link AUDIT_DESCRIPTION_PATTERNS} reads each shape.
 */
@Injectable({ providedIn: 'root' })
export class AuditDescriptionService {
  private readonly translate = inject(TranslateService);
  private readonly enumLabels = inject(EnumLabelService);

  /**
   * QA D330: the entity in the reader's language. Rows carry it as an enum
   * (LAB_RESULT) or a class name (LabTestDefinition); both read the same.
   */
  entityLabel(entityType: string | null | undefined): string {
    if (!entityType) return '--';
    const code = entityType.replaceAll(/([a-z0-9])([A-Z])/g, '$1_$2').toUpperCase();
    return this.enumLabels.transform(code, 'auditEntityType');
  }

  describe(row: DescribableAuditRow): string {
    const description = (row.eventDescription ?? '').trim();
    if (
      row.eventType !== 'LAB_SPECIMEN_UPDATED' &&
      row.eventType?.startsWith('LAB_') &&
      (WRITE_DESCRIPTION.test(description) ||
        description === row.eventType ||
        row.eventType === 'LAB_RESULT_CORRECTED')
    ) {
      const label = this.enumLabels.knownLabel(row.eventType, 'auditEventType');
      if (label && row.eventType === 'LAB_RESULT_CORRECTED' && row.details) {
        try {
          const values = JSON.parse(row.details);
          if (typeof values?.oldValue === 'string' && typeof values?.newValue === 'string') {
            return `${label} · ${values.oldValue} → ${values.newValue}`;
          }
        } catch {
          return label;
        }
      }
      if (label) return label;
    }
    // QA D330: a generic write row reads as the action and the entity; the
    // route stays in the tooltip.
    const write = WRITE_DESCRIPTION.exec(description);
    // QA D4226: a route that names its own action reads as that action.
    const routeKey = WRITE_ROUTE_KEYS[routeOf(description)];
    if (routeKey) return this.translate.instant(routeKey);
    if (write) {
      const entity = row.entityType
        ? this.entityLabel(row.entityType)
        : this.translate.instant('AUDIT.WRITE_ENTITY_UNKNOWN');
      return this.translate.instant(WRITE_ACTION_KEYS[write[1]], { entity });
    }
    if (!description) return '--';
    const display = (text: string): string =>
      BILLING_DESCRIPTION.test(description) ? text.replaceAll(INTERNAL_REFERENCE, '$1…') : text;
    for (const pattern of AUDIT_DESCRIPTION_PATTERNS) {
      const match = pattern.re.exec(description);
      if (match) return display(this.render(pattern, match));
    }
    return display(description.replaceAll(RAW_TOKEN, (token) => this.label(token)));
  }

  private render(pattern: AuditDescriptionPattern, match: RegExpExecArray): string {
    const values: Record<string, string> = {};
    (pattern.params ?? []).forEach((name, i) => {
      const raw = match[i + 1] ?? '';
      const domain = pattern.localise?.[name];
      values[name] = domain ? this.localise(raw, domain) : raw;
    });
    const text: unknown = this.translate.instant(pattern.key, values);
    return typeof text === 'string' ? text.replaceAll(/\s{2,}/g, ' ').trim() : match[0];
  }

  private localise(value: string, domain: AuditParamDomain): string {
    if (domain === 'labApprovalStatus') {
      return this.lookup(labApprovalCode(value), 'LAB.APPROVAL_STATUS', true);
    }
    // QA D869: an unknown refusal reason stays verbatim.
    if (domain === 'scopeRefusal') return this.lookup(value, 'AUDIT.SCOPE_REFUSAL', false);
    if (domain === 'enum') {
      // A code with no portal-wide label (CHW, PRIOR_AUTH…) is read under AUDIT.CODE.
      const label = this.label(value);
      return label === value ? this.lookup(value, 'AUDIT.CODE', true) : label;
    }
    if (domain.startsWith('phrase:')) return this.phrase(value, domain.slice('phrase:'.length));
    if (domain === 'featureKey') {
      const titleKey = featureKeyTitleKey(value);
      return titleKey ? this.translate.instant(titleKey) : value;
    }
    if (domain === 'flagState') return this.lookup(value.toUpperCase(), 'AUDIT.FLAG_STATE', false);
    return this.label(value, domain);
  }

  /** A code under `group`; an unknown code (or, when `codesOnly`, anything not a code) stays verbatim. */
  private lookup(value: string, group: string, codesOnly: boolean): string {
    if (codesOnly && !CODE.test(value)) return value;
    const key = `${group}.${value}`;
    const label: unknown = this.translate.instant(key);
    return typeof label === 'string' && label !== key ? label : value;
  }

  /**
   * QA D894: a fixed English phrase the server writes inside a description
   * ("emergency broadcast", "lab result") under AUDIT.<group>.<UPPER_SNAKE>.
   * An empty value reads as nothing; an unknown phrase stays verbatim.
   */
  private phrase(value: string, group: string): string {
    const slug = value
      .toUpperCase()
      .replaceAll(/[^A-Z0-9]+/g, ' ')
      .trim()
      .replaceAll(' ', '_');
    if (!slug) return '';
    const key = `AUDIT.${group}.${slug}`;
    const label: unknown = this.translate.instant(key);
    return typeof label === 'string' && label !== key ? label : value;
  }

  /**
   * QA D774: a role or enum token in the reader's language. Only a real label
   * replaces it: a token with none (GLU, HB_A1C) is an identifier and is kept
   * verbatim. QA D908: "has a label" is asked of the label vocabulary, not
   * read off the text — ACTIVATE's English label "Activate" reads exactly like
   * the prettified code, and the comparison showed English readers the raw
   * token.
   */
  private label(value: string, domain?: string): string {
    if (!CODE.test(value)) return value;
    const role = value.startsWith('ROLE_');
    const code = (role ? bareRole(value) : value) ?? value;
    const group = role ? 'role' : domain;
    return this.enumLabels.knownLabel(code, group) ?? value;
  }
}
