# Pharmacy Module — User Guide & Runbook (French-first)

> Guide synthétique pour le personnel pharmacie et les opérateurs HMS.
> Document vivant — la source de vérité reste `docs/pharmacy-implementation-plan.md`.

## 1. Rôles et permissions (résumé)

| Rôle | Peut faire |
|---|---|
| `PHARMACIST` | Dispenser, gérer files, imprimer reçus, valider paiements |
| `PHARMACY_INVENTORY_CLERK` | Réception, ajustements stock, inventaire |
| `PHARMACY_STORE_MANAGER` | Tout du clerc + seuils de réapprovisionnement, rapports expiration |
| `BILLING_SPECIALIST` | Paiements, factures, réconciliation |
| `CLAIMS_REVIEWER` | Créer/soumettre/accepter/rejeter/payer les claims, exports CSV et FHIR |
| `HOSPITAL_ADMIN` | Registre pharmacie, catalogue médicaments, supervision |
| `PATIENT` | Portail : factures, notifications, historique médicaments |

## 2. Parcours "jour typique"

### 2.1 Matin — pharmacien hospitalier (Tier 1)
1. `/pharmacy/dispensing` — consulter la file d'attente des ordonnances.
2. Pour chaque ordonnance :
   - Si stock suffisant → dispenser, le stock est décrémenté automatiquement.
   - Si rupture partielle → dispenser ce qui est disponible, router le reste via `/pharmacy/stock-routing`.
   - Si rupture totale → trois options : partenaire (Tier 2), impression patient (Tier 3), back-order.
3. `/pharmacy/checkout` — encaisser (espèces ou mobile money), imprimer le reçu FR.
   - **Mobile money = saisie manuelle.** e-Keneya n’est relié à aucun opérateur : choisir l’opérateur (Orange Money, Moov Money ou autre opérateur) et taper la référence de la transaction lue sur le téléphone du patient. Vérifier ensuite la référence sur le relevé marchand de l’opérateur. La clôture de caisse totalise Orange Money et Moov Money à part ; une ancienne ligne sans opérateur s’affiche « Opérateur non précisé ».
   - **Jamais de données de carte.** Ne saisir ni numéro de carte, ni cryptogramme, ni code PIN dans la référence ou les notes : un numéro de carte (13 à 19 chiffres valides) est refusé.

### 2.2 Soir — responsable pharmacie
1. `/pharmacy/inventory` — revoir alertes de réapprovisionnement.
2. `/pharmacy/stock-adjustment` — saisir pertes, retours, casses (motif obligatoire).
3. `/pharmacy/claims` — revue quotidienne des claims AMU et export CSV.

### 2.3 Patient (portail)
- Factures pharmacie, historique paiements, historique médicaments, notifications SMS.

## 3. Notifications SMS (toutes en français)

| Événement | Destinataire | Déclencheur |
|---|---|---|
| Prêt pour retrait | Patient | Dispense créée |
| Rupture de stock | Patient | Routage externe ou back-order |
| Rappel de renouvellement | Patient | Programmé selon jours-de-stock |
| Offre d'ordonnance | Pharmacie partenaire ou communautaire | `routeToPartner` **ou** `POST /prescriptions/{id}/dispatch-sms` |
| Rappel (2h) | Pharmacie partenaire | Planificateur (pas de réponse) |
| Refus auto (4h) | Pharmacie partenaire | Planificateur |
| Offre reprise | Pharmacie précédente | Nouveau dispatch SMS de la même ordonnance |
| Accepté par partenaire | Patient | Réponse `1` du partenaire |
| Délivré par partenaire | Patient | Réponse `3` du partenaire (après acceptation) |

## 4. Canal SMS partenaire (Phase 7a)

- Endpoint inbound : `POST /webhooks/partner-sms`
- En-têtes requis (fail-closed si le secret n'est pas configuré) :
  - `X-HMS-Partner-Timestamp: <secondes Unix>` — refusé s'il s'écarte de plus de 5 minutes de l'horloge du serveur ;
  - `X-HMS-Partner-Signature: v1=<hex(HMAC-SHA256(secret, timestamp + "." + corps brut))>` — même contrat que les webhooks sortants (`WebhookSigner`).
  La signature couvre le corps exact ; une même requête signée n'est acceptée qu'une fois. Le secret lui-même ne circule plus.
- Corps accepté : `{ "from": "+226...", "body": "1 ABC12" }`
- **`from` est obligatoire.** Le secret partagé est commun à toutes les pharmacies : il autorise
  la passerelle, pas la pharmacie. Une réponse n'est appliquée que si le numéro expéditeur
  correspond au `phoneNumber` de la pharmacie destinataire **et** qu'une seule décision ouverte
  porte la référence citée. La comparaison porte sur les 8 derniers chiffres (le numéro national) :
  `70 70 70 70` ≡ `+22670707070` ≡ `0022670707070`, un champ contenant deux numéros
  (`70707070 / 70111222`) accepte l'un ou l'autre, et un poste (`+22670707070 poste 12`) est
  ignoré. Ces écritures faisaient auparavant refuser toutes les réponses de la pharmacie, avec une
  alerte de sécurité à chaque fois.
  Sinon : réponse ignorée, `WARN` applicatif et événement d'audit `SECURITY_ALERT_TRIGGERED`
  (l'offre reste ouverte et sera auto-refusée à 4h — à surveiller).
- **Seule la réponse structurée est interprétée.** Le message d'offre indique la réponse exacte
  à envoyer (`« 1 ABC12 » pour accepter, « 2 ABC12 » pour refuser`) ; seules ces formes sont
  comprises :
  - le message entier est un code + la référence : `1 ABC12`, `« 1 ABC12 »`, `"1 ABC12"`,
    `1-ABC12` (guillemets, apostrophes, espaces et point final tolérés) ;
  - ou la forme instruite `« 1 ABC12 »` à l'intérieur d'un message, **à condition qu'elle ne
    soit pas contredite** — une offre citée intégralement contient à la fois `« 1 ABC12 »` et
    `« 2 ABC12 »` (nos mots, pas ceux de la pharmacie) et ne décide donc rien.
- **Aucune interprétation du texte libre.** `oui`, `non`, `refus`, `délivré`, un code en début de
  ligne dans une citation : plus rien de tout cela n'est deviné. Le texte lu appartenait souvent à
  notre propre message renvoyé par le téléphone (la posologie, la note du prescripteur, notre
  « pour refuser »), ce qui produisait de vraies erreurs cliniques — une note commençant par
  « 3 boîtes si possible » annonçait au patient une délivrance qui n'avait pas eu lieu.
- **Une réponse non structurée n'est pas perdue : elle remonte à un humain.** `WARN` applicatif et
  événement d'audit `SECURITY_ALERT_TRIGGERED` nommant l'ordonnance (si la référence est
  identifiable) et le numéro masqué — comme pour un expéditeur non reconnu. Quelqu'un doit lire le
  SMS dans la passerelle et agir (répondre à la pharmacie, ou utiliser `partner-respond` /
  `partner-dispense-confirm` dans l'application). Le corps du message n'est **pas** copié dans
  l'audit : il peut contenir le médicament et les initiales du patient.
- Codes de réponse :
  - `1 <ref>` → accepter (décision `PENDING` uniquement)
  - `2 <ref>` → refuser (décision `PENDING` uniquement)
  - `3 <ref>` → confirmer la délivrance — **uniquement après un `1`** (décision `ACCEPTED`),
    comme l'endpoint personnel `partner-dispense-confirm`. Un `3` sur une offre non acceptée
    est ignoré : le patient ne doit pas être averti d'une délivrance que personne n'a acceptée.
- Planificateur : relance à 2h, refus auto à 4h (configurable via `pharmacy.partner.scheduler.*`).
- Envoi SMS vers une pharmacie communautaire : `POST /prescriptions/{id}/dispatch-sms`. L'ordonnance
  doit être `SIGNED`, `TRANSMITTED`, `PARTNER_REJECTED` ou `PENDING_STOCK` ; elle passe à
  `SENT_TO_PARTNER` (donc hors file de dispensation interne). Un nouveau dispatch reprend l'offre
  précédente (statut `CANCELLED`, ancienne référence inopérante, pharmacie précédente prévenue) ;
  une décision de type `BACKORDER` n'est pas reprise, la date de réapprovisionnement est conservée.

## 5. Claims AMU (Phase 6)

- Cycle : `DRAFT → SUBMITTED → ACCEPTED → PAID` (ou `REJECTED`).
- Tenant-scoped : chaque requête est validée contre l'hôpital actif de l'utilisateur.
- Export CSV : `GET /pharmacy/claims/export/csv?status=SUBMITTED&status=ACCEPTED`
- Export FHIR : `GET /pharmacy/claims/export/fhir?status=SUBMITTED&status=ACCEPTED`
- Tous les changements de statut émettent un événement d'audit `CLAIM_SUBMITTED`.

## 6. Couverture audit (T-69)

Les événements suivants sont émis pour la pharmacie (enum `AuditEventType`) :

| Événement | Source |
|---|---|
| `STOCK_RECEIPT`, `STOCK_ADJUSTMENT`, `STOCK_TRANSFER`, `STOCK_RETURN`, `STOCK_REORDER_ALERT` | Services inventaire |
| `DISPENSE_CREATED`, `DISPENSE_CANCELLED` | `DispenseService` |
| `PRESCRIPTION_ROUTED_EXTERNAL`, `PRESCRIPTION_SENT_TO_PARTNER`, `PRESCRIPTION_PRINTED`, `PRESCRIPTION_BACKORDER` | `StockOutRoutingService` |
| `CLAIM_SUBMITTED` | `PharmacyClaimService` (toutes transitions) |
| `PRESCRIPTION_CREATED/UPDATED/DISCONTINUED` | `PrescriptionService` |
| `PRESCRIPTION_QUEUE_CLAIMED`, `PRESCRIPTION_QUEUE_CLAIM_RELEASED`, `PRESCRIPTION_QUEUE_CLAIM_TAKEN_OVER`, `PRESCRIPTION_QUEUE_CLAIM_EXPIRED` | `PrescriptionQueueClaimService` (G13, voir § 10) |

## 7. Sécurité — revue synthétique (T-70)

- **Tenant isolation** : `RoleValidator.requireActiveHospitalId()` dans chaque service pharmacie.
- **RBAC** : `@PreAuthorize` sur tous les contrôleurs pharmacy + contraintes dans `SecurityConfig`.
- **Webhook partenaire** : corps signé HMAC-SHA256 avec horodatage (fenêtre de 5 min, rejeu refusé), CSRF-exempt, `permitAll` pour JWT stateless.
- **PHI** : aucun nom complet de patient dans les SMS partenaires (initiales uniquement).
- **Audit** : tous les événements critiques sont tracés avec `userId` et `resourceId`.
- **Secrets** : `pharmacy.partner.webhook.secret`, Twilio, mobile money → jamais en dur, lus via `@Value`.

## 8. Limitations MVP connues

- Pas de queue offline côté pharmacien (T-68) — repli papier documenté.
- Pas de signature dual pour substances contrôlées (Phase v2).
- Pas de FHIR exposé côté partenaires externes (Phase 7c).
- Perf tests stockage/dispense non automatisés (Phase v2).

## 9. Configuration clé

| Propriété | Défaut | Description |
|---|---|---|
| `pharmacy.partner.webhook.secret` | (vide → 401) | Secret pour le webhook SMS partenaire |
| `pharmacy.partner.scheduler.interval-ms` | `900000` (15 min) | Fréquence du planificateur de relance |
| `pharmacy.partner.scheduler.initial-delay-ms` | `60000` | Délai initial au démarrage |

## 10. Prise en charge d'une ordonnance dans la file de travail (G13)

Un pharmacien peut **prendre en charge** une ligne de la file de délivrance
(« En préparation par … »), la **libérer**, ou **reprendre** celle d'un
collègue. Ouvrir le formulaire de délivrance prend la ligne en charge ; le
fermer sans délivrer la libère. Les filtres **Toutes / Les miennes / Non
prises en charge** sont au-dessus de la file, qui se recharge toutes les
minutes tant que l'onglet est visible.

La prise en charge est **indicative** : aucune délivrance, préparation,
orientation, question au prescripteur, annulation ou envoi SMS n'est jamais
refusé à cause d'elle. Seule une *prise en charge* simple d'une ligne déjà
tenue par un collègue est refusée (409) : il faut la **reprendre**, ce qui
est audité.

| Variable | Défaut | Effet |
|---|---|---|
| `PHARMACY_WORK_QUEUE_CLAIM_ENABLED` (`pharmacy.work-queue.claim.enabled`) | `true` | Interrupteur. À `false` : les trois points d'accès de prise en charge répondent 404, la file n'affiche plus rien de la prise en charge et ignore `claim=` ; les libérations automatiques continuent (aucune prise en charge ne « revient » quand on rallume). |
| `PHARMACY_WORK_QUEUE_CLAIM_TTL` (`pharmacy.work-queue.claim.ttl`) | `PT15M` | Durée d'une prise en charge non renouvelée. Calculée à la lecture (aucune tâche planifiée) ; la durée n'est pas stockée par ligne, un changement s'applique donc aussitôt aux prises en charge existantes. Reprendre en charge sa propre ligne (rouvrir le formulaire) renouvelle le délai. |

**Ce qui met fin à une prise en charge** : la délivrance (`DISPENSED`), la
préparation pour retrait (`PREPARED`), l'orientation vers un partenaire ou
l'impression (`ROUTED`), la mise en commande (`BACK_ORDERED`), la question au
prescripteur (`CLARIFICATION_REQUESTED`), l'envoi SMS réussi (`DISPATCHED`),
l'annulation ou la modification par le prescripteur (`WITHDRAWN` /
`CHANGED`). Un envoi SMS échoué (TRANSMISSION_FAILED) et la non-présentation
chez le partenaire la conservent.

**Lire les quatre événements d'audit** (entité `PRESCRIPTION`, `resourceId` =
l'ordonnance ; descriptions avec identifiants, horodatages et codes
seulement, jamais de nom) :

| Événement | Signification |
|---|---|
| `PRESCRIPTION_QUEUE_CLAIMED` | L'acteur a pris la ligne en charge. |
| `PRESCRIPTION_QUEUE_CLAIM_RELEASED` | La prise en charge a pris fin : libérée par son titulaire (`RELEASED`), ou le travail sur l'ordonnance s'est terminé (code de motif ci-dessus). Un prescripteur, ou un envoi SMS par un rôle non pharmacie, apparaît ici, jamais en reprise. |
| `PRESCRIPTION_QUEUE_CLAIM_TAKEN_OVER` | Un autre utilisateur de la file a repris la ligne : explicitement (bouton Reprendre) ou en agissant dessus (« by DISPENSED », etc.). La description donne l'identifiant du titulaire précédent et l'heure de sa prise en charge. |
| `PRESCRIPTION_QUEUE_CLAIM_EXPIRED` | Une écriture ultérieure a trouvé une prise en charge échue et l'a remplacée ou supprimée. Une prise en charge échue que personne ne touche ne laisse pas d'événement EXPIRED : l'événement CLAIMED et la durée suffisent à prouver qu'elle a expiré. |

Tous ces événements sont écrits **après la validation** de la transaction :
une action annulée (rollback) ne laisse aucune trace de prise en charge.

Après le déploiement de V179, vérifier sur prod que
`\dp clinical.prescription_queue_claims` montre `hms_app` ; sinon, accorder
les droits à la main (`R__prod_role_grants.sql`).
