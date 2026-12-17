import type { TranslationObject } from '@ngx-translate/core';
import { isSupportedLang, type SupportedLang } from './app-locale';

interface Guidance {
  noPrice: string;
  badge: string;
  emergency: string;
  inpatient: string;
  request: string;
  approval: string;
  exceptions: string;
}

const guidance: Record<SupportedLang, Guidance> = {
  en: {
    noPrice:
      'This medicine has no sale price. Ask the hospital administrator or accountant to set it in the inventory.',
    badge: 'No sale price',
    emergency:
      'Emergency dispensing requires a reason. It is recorded under your name and reviewed by accounting.',
    inpatient:
      'For an inpatient, the charge goes on the stay without an amount until a price is set.',
    request: 'Ask accounting or a hospital administrator for a deferral',
    approval:
      'Only a hospital administrator or accountant at this hospital can approve or reject a billing deferral. You cannot approve your own request.',
    exceptions:
      'Without a price, dispensing is limited to inpatients and documented emergencies. Only a store manager or hospital administrator can declare an item free of charge with a reason.',
  },
  fr: {
    noPrice:
      'Ce médicament n’a pas de prix de vente. Demandez à l’administrateur de l’établissement ou au comptable de le fixer dans l’inventaire.',
    badge: 'Sans prix de vente',
    emergency:
      'En urgence, indiquez le motif de la délivrance. Il sera enregistré à votre nom et vérifié par la comptabilité.',
    inpatient:
      'Pour un patient hospitalisé, la délivrance est inscrite au compte du séjour sans montant en attendant la fixation du prix.',
    request: 'Demander un report à la comptabilité ou à un administrateur de l’établissement',
    approval:
      'Seuls un administrateur ou un comptable de cet établissement peuvent accepter ou refuser un report de facturation. Vous ne pouvez pas approuver votre propre demande.',
    exceptions:
      'Sans prix, la délivrance est réservée aux patients hospitalisés et aux urgences justifiées. Seuls le responsable du magasin ou un administrateur peuvent déclarer la gratuité avec un motif.',
  },
  es: {
    noPrice:
      'Este medicamento no tiene precio de venta. Pida al administrador o al contable del hospital que lo fije en el inventario.',
    badge: 'Sin precio de venta',
    emergency:
      'En caso de urgencia, indique el motivo de la dispensación. Se registrará a su nombre y lo revisará contabilidad.',
    inpatient:
      'Para un paciente hospitalizado, la dispensación se registra en la cuenta de la estancia sin importe hasta que se fije el precio.',
    request: 'Solicitar un aplazamiento a contabilidad o al administrador del hospital',
    approval:
      'Solo un administrador o un contable de este hospital puede aprobar o rechazar un aplazamiento de facturación. No puede aprobar su propia solicitud.',
    exceptions:
      'Sin precio, solo se dispensa a pacientes hospitalizados o en urgencias justificadas. Solo el responsable del almacén o un administrador puede declarar la gratuidad con un motivo.',
  },
};

/** Keep the guidance identical at the counter, in the inventory and on the payment screen. */
export function withPharmacyGuidance(bundle: TranslationObject, lang: string): TranslationObject {
  if (!isSupportedLang(lang) || !bundle['PHARMACY_MONEY']) return bundle;
  const text = guidance[lang];
  const section = (object: TranslationObject, key: string) => object[key] as TranslationObject;
  const money = section(bundle, 'PHARMACY_MONEY');
  const handover = section(money, 'HANDOVER');
  const dispensing = section(bundle, 'R81_DISPENSING');
  return {
    ...bundle,
    PHARMACY_CHECKOUT: { ...section(bundle, 'PHARMACY_CHECKOUT'), NO_PRICE: text.noPrice },
    PHARMACY_SALE: { ...section(bundle, 'PHARMACY_SALE'), NO_PRICE: text.noPrice },
    R81_DISPENSING: {
      ...dispensing,
      FREE: { ...section(dispensing, 'FREE'), UNPRICED: text.badge },
    },
    PHARMACY_MONEY: {
      ...money,
      HANDOVER: {
        ...handover,
        STATUS: {
          ...section(handover, 'STATUS'),
          NOT_PRICED: text.noPrice + ' ' + text.exceptions,
        },
      },
      DEFERRAL: {
        ...section(money, 'DEFERRAL'),
        REQUEST_TITLE: text.request,
        REQUEST_HINT: text.approval,
        UNPRICED_INTRO: text.noPrice + ' ' + text.emergency,
        UNPRICED_OPEN_STAY: text.inpatient + ' ' + text.noPrice,
      },
    },
  };
}
