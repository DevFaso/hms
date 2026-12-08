import { ChangeDetectionStrategy, Component, signal } from '@angular/core';
import { RouterLink } from '@angular/router';

import { LegalPageComponent } from '../legal/legal-page';
import { initialLegalLang } from '../legal/legal-lang';

/**
 * QA D6400 / D6401 (r94): the public privacy policy of e-Keneya, French first.
 *
 * It replaces a text written for the project's former name, dated April 2026,
 * that ignored Burkina Faso law and contradicted the minors rule (it said the
 * service was for people aged 17 and over). Its content follows the project's
 * compliance inventory under law n° 037-2026/ALP: each health facility is the
 * controller of its records and e-Keneya (BITNEST TECH SARL) is its processor, and
 * the controller of its own processing (patient portal and app accounts,
 * technical monitoring). Minors follow the provisional rule of 2026-11-27
 * (13 / 15 / 18). Security is described in general terms only.
 *
 * Provisional, pending legal review. The mobile apps open this page.
 */
@Component({
  selector: 'app-privacy-policy',
  standalone: true,
  imports: [LegalPageComponent, RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <main>
      <app-legal-page
        [(lang)]="lang"
        titleFr="Politique de confidentialité"
        titleEn="Privacy policy"
      >
        @if (lang() === 'fr') {
          <section>
            <h2>1. Qui sommes-nous</h2>
            <p>
              e-Keneya est une plateforme numérique de gestion hospitalière destinée aux cliniques
              et établissements de santé du Burkina Faso. Elle réunit le dossier du patient, les
              soins, le laboratoire, l'imagerie, la pharmacie et la facturation, ainsi qu'un portail
              patient et des applications mobiles par lesquels le patient consulte son dossier.
              e-Keneya est exploitée par la société BITNEST TECH SARL.
            </p>
            <p>
              Cette politique explique quelles données personnelles sont traitées, pourquoi, par
              qui, combien de temps, et comment exercer vos droits. Elle s'applique au portail web
              e-Keneya et aux applications mobiles e-Keneya, qui utilisent le même service.
            </p>
          </section>

          <section>
            <h2>2. Qui est responsable de vos données</h2>
            <ul>
              <li>
                <strong>L'établissement de santé</strong> qui vous soigne (clinique, hôpital,
                cabinet) est le <strong>responsable du traitement</strong> de votre dossier médical,
                de votre facturation et des accès de son personnel. C'est lui qui décide de l'usage
                de ces données.
              </li>
              <li>
                <strong>e-Keneya (BITNEST TECH SARL)</strong> agit comme
                <strong>sous-traitant</strong> de l'établissement pour ces dossiers : elle les
                héberge et en assure la maintenance, uniquement selon les instructions de
                l'établissement, dans le cadre d'une convention écrite (article 10 de la loi n°
                037-2026/ALP).
              </li>
              <li>
                e-Keneya est <strong>responsable du traitement</strong> de ses propres traitements :
                les comptes du portail patient et des applications mobiles, la supervision technique
                de la plateforme, la gestion de ses établissements clients et son site
                d'information.
              </li>
            </ul>
          </section>

          <section>
            <h2>3. Les données traitées</h2>
            <ul>
              <li>
                <strong>Identité et coordonnées :</strong> nom, date de naissance, sexe, téléphone,
                adresse électronique, adresse, contact d'urgence, photo d'identification.
              </li>
              <li>
                <strong>Données de santé :</strong> consultations, diagnostics, allergies,
                constantes, ordonnances et dispensations, résultats de laboratoire, imagerie et
                comptes rendus, hospitalisations, soins infirmiers, suivi de grossesse et
                d'accouchement, vaccinations, consentements aux soins, documents et images
                médicales.
              </li>
              <li>
                <strong>Données administratives et financières :</strong> numéro de dossier,
                assurance ou mutuelle et numéro de police, factures, paiements.
              </li>
              <li>
                <strong>Données de compte :</strong> identifiant, mot de passe (conservé sous forme
                hachée, jamais lisible), préférences de notification, choix de partage, messages
                échangés avec l'équipe soignante et documents que vous déposez.
              </li>
              <li>
                <strong>Données techniques et de sécurité :</strong> journal des connexions et des
                consultations de dossier (qui, quand, quelle action), adresse IP, type de
                navigateur.
              </li>
              <li>
                <strong>Données du personnel des établissements :</strong> identité, fonction,
                numéro d'ordre professionnel, plannings et rattachements.
              </li>
            </ul>
          </section>

          <section>
            <h2>4. Pourquoi et sur quelle base légale</h2>
            <table>
              <thead>
                <tr>
                  <th scope="col">Finalité</th>
                  <th scope="col">Base légale (loi n° 037-2026/ALP)</th>
                </tr>
              </thead>
              <tbody>
                <tr>
                  <td>Diagnostic, soins, continuité des soins, gestion du service de santé</td>
                  <td>
                    Soins par des professionnels de santé tenus au secret (art. 11) ; en urgence,
                    sauvegarde des intérêts vitaux
                  </td>
                </tr>
                <tr>
                  <td>Facturation, encaissement, prise en charge par l'assurance ou la mutuelle</td>
                  <td>Exécution du contrat de soins et obligations comptables légales (art. 11)</td>
                </tr>
                <tr>
                  <td>Compte du portail patient et des applications mobiles</td>
                  <td>Contrat (conditions générales d'utilisation) et votre consentement</td>
                </tr>
                <tr>
                  <td>
                    Partage de votre dossier avec un autre établissement, transmission d'une
                    ordonnance à la pharmacie de votre choix par SMS
                  </td>
                  <td>Votre consentement exprès, que vous pouvez retirer</td>
                </tr>
                <tr>
                  <td>
                    Codes de vérification, rappels de rendez-vous, avis « résultat disponible »
                  </td>
                  <td>
                    Sécurité du compte et soins ; ces messages ne contiennent aucune information
                    médicale
                  </td>
                </tr>
                <tr>
                  <td>Traçabilité des accès, sécurité, supervision technique</td>
                  <td>Obligation de sécurité (art. 23 et 31)</td>
                </tr>
              </tbody>
            </table>
            <p>
              Vos données ne sont <strong>jamais vendues</strong> ni utilisées pour de la publicité.
              Aucun message de promotion ne vous est envoyé sans votre accord préalable. Les alertes
              cliniques de la plateforme sont des aides : la décision appartient toujours au
              professionnel de santé.
            </p>
          </section>

          <section>
            <h2>5. Qui peut voir vos données</h2>
            <ul>
              <li>
                <strong>Le personnel de l'établissement</strong> qui vous soigne, chacun selon son
                rôle : l'accueil, par exemple, ne voit pas les notes cliniques. Chaque consultation
                de votre dossier est enregistrée et vous pouvez voir qui l'a consulté depuis votre
                espace patient.
              </li>
              <li>
                <strong>Un autre établissement</strong> où vous êtes inscrit, seulement si vous
                n'avez pas désactivé le partage de votre dossier. En cas d'urgence vitale, un accès
                exceptionnel peut être ouvert ; il est justifié, limité dans le temps et contrôlé.
              </li>
              <li>
                <strong>Votre assurance ou votre mutuelle</strong>, en cas de tiers payant : seules
                les informations nécessaires à la prise en charge (identité, numéro d'assuré, actes
                et montants facturés).
              </li>
              <li>
                <strong>La pharmacie de votre choix</strong>, si vous acceptez qu'une ordonnance lui
                soit transmise : un code de référence et le médicament, jamais votre nom ni votre
                diagnostic. Les médicaments sensibles ne sont jamais transmis par SMS.
              </li>
              <li>
                <strong>Les prestataires techniques</strong> d'e-Keneya, qui agissent sur ses
                instructions et sont tenus à la confidentialité : hébergement, envoi des SMS
                (opérateur de téléphonie), envoi des courriels (fournisseur de messagerie),
                supervision technique.
              </li>
              <li>
                <strong>Les autorités</strong>, lorsque la loi l'impose (par exemple les
                déclarations sanitaires, sous forme de statistiques sans identité).
              </li>
            </ul>
          </section>

          <section>
            <h2>6. Hébergement et transferts hors du Burkina Faso</h2>
            <p>
              La plateforme est hébergée par des prestataires d'hébergement en nuage dont les
              centres de données se trouvent hors du Burkina Faso, notamment aux États-Unis.
              Certains prestataires d'envoi de SMS et de courriels et de supervision technique sont
              également situés à l'étranger.
            </p>
            <p>
              La loi n° 037-2026/ALP prévoit que les données de santé identifiantes sont hébergées
              sur le territoire national sauf dérogation (art. 43), et que tout transfert vers
              l'étranger est soumis à l'autorisation préalable de l'autorité de protection des
              données (art. 37 et 46). Les données de patients ne sont hébergées hors du Burkina
              Faso qu'avec ces autorisations ; à défaut, elles seront hébergées au Burkina Faso. Les
              échanges sont chiffrés et les journaux envoyés à l'étranger pour la supervision ne
              contiennent ni nom ni contenu clinique.
            </p>
          </section>

          <section>
            <h2>7. Durées de conservation</h2>
            <p>
              Les données sont conservées le temps nécessaire à leur finalité. Faute de durée fixée
              par un texte burkinabè, e-Keneya retient les durées de référence suivantes, que
              l'établissement peut adapter lorsqu'une règle l'impose :
            </p>
            <ul>
              <li>
                dossier médical : 10 ans après le dernier contact avec l'établissement ; pour un
                mineur, jusqu'à 10 ans après sa majorité ;
              </li>
              <li>pièces comptables et factures : 10 ans ;</li>
              <li>journal des accès et de sécurité : 6 ans ;</li>
              <li>
                compte du portail patient : tant qu'il est utilisé, puis désactivé après 3 ans sans
                connexion ;
              </li>
              <li>codes de vérification à usage unique : quelques minutes.</li>
            </ul>
            <p>
              Le dossier médical ne peut pas être effacé avant la fin de sa durée de conservation ;
              les données non médicales (compte, contacts, préférences) peuvent l'être à votre
              demande.
            </p>
          </section>

          <section>
            <h2>8. Sécurité</h2>
            <p>
              e-Keneya et les établissements mettent en œuvre des mesures techniques et
              organisationnelles adaptées aux données de santé : échanges chiffrés, chiffrement des
              informations les plus sensibles, mots de passe hachés, double authentification pour
              les comptes d'administration, accès limité selon le rôle et l'établissement, journal
              des accès, sauvegardes régulières, et personnel tenu au secret professionnel. En cas
              de violation de données présentant un risque, l'établissement en informe l'autorité de
              protection des données dans les 48 heures et vous prévient si le risque est élevé ;
              e-Keneya l'alerte sans délai.
            </p>
          </section>

          <section>
            <h2>9. Mineurs</h2>
            <p>
              La majorité est fixée à 18 ans. Le parent ou le représentant légal exerce le droit
              d'accès d'un mineur (art. 14). Sur le portail et les applications :
            </p>
            <ul>
              <li>
                <strong>Moins de 13 ans :</strong> pas de compte personnel. Le dossier de l'enfant
                est suivi par son parent ou son tuteur légal.
              </li>
              <li>
                <strong>13 et 14 ans :</strong> un compte personnel en lecture seule peut être
                ouvert à l'accueil avec un parent. L'adolescent ne peut ni accorder un accès, ni
                modifier les partages ou les consentements.
              </li>
              <li>
                <strong>15 à 17 ans :</strong> compte personnel. L'adolescent peut seul désactiver
                un partage et retirer son accord aux SMS et courriels ; tout nouvel accès accordé à
                un tiers et toute réactivation d'un partage exigent l'accord d'un parent.
              </li>
              <li>
                <strong>18 ans :</strong> les liens avec les parents et les accès qu'ils avaient
                accordés prennent fin automatiquement.
              </li>
            </ul>
            <p>
              Les informations sensibles (VIH, infections sexuellement transmissibles, grossesse,
              contraception, violences sexuelles, santé mentale, addictions) ne sont jamais montrées
              aux mandataires, qu'il s'agisse de parents, de tuteurs ou de proches.
            </p>
          </section>

          <section>
            <h2>10. Vos droits</h2>
            <p>Conformément à la loi n° 037-2026/ALP, vous disposez des droits suivants :</p>
            <ul>
              <li>droit d'être informé de l'usage de vos données (art. 13) ;</li>
              <li>droit d'accès à vos données et d'en obtenir une copie (art. 14) ;</li>
              <li>droit de connaître la logique d'un traitement qui vous concerne (art. 15) ;</li>
              <li>droit d'opposition, pour un motif légitime (art. 16) ;</li>
              <li>droit de rectification et d'effacement (art. 17) ;</li>
              <li>droit à la portabilité de vos données (art. 19) ;</li>
              <li>
                droit de retirer à tout moment un consentement donné (partage, SMS, courriels), sans
                effet sur ce qui a été fait auparavant ;
              </li>
              <li>
                en matière médicale, droit de vous opposer à l'accès de vos proches à votre dossier
                après votre décès, sauf intérêt légitime de vos héritiers (art. 14).
              </li>
            </ul>
            <p>
              <strong>Comment les exercer :</strong> depuis votre espace patient (rubrique « Accéder
              à mon dossier ou le rectifier »), auprès de l'accueil ou du service des dossiers de
              votre établissement de santé, ou en écrivant à e-Keneya à l'adresse
              <a href="mailto:privacy&#64;bitnesttechs.com">privacy&#64;bitnesttechs.com</a>. Une
              pièce d'identité peut vous être demandée. Une demande d'accès reçoit une réponse sous
              30 jours, une demande de rectification sous deux mois au plus.
            </p>
            <p>
              <strong>Réclamation :</strong> vous pouvez saisir l'Autorité de régulation de la
              communication et du traitement des données à caractère personnel (ARCOD), autorité
              burkinabè de protection des données qui a succédé à la Commission de l'informatique et
              des libertés (CIL).
            </p>
          </section>

          <section>
            <h2>11. Navigateur et applications mobiles</h2>
            <p>
              Le portail enregistre dans votre navigateur ce qui est nécessaire à son fonctionnement
              (session de connexion, langue choisie). Il n'utilise aucun cookie publicitaire. Des
              mesures techniques de performance et d'erreurs sont collectées, après suppression des
              identifiants. Les applications mobiles e-Keneya utilisent le même service, les mêmes
              données et la même politique de confidentialité que le portail web.
            </p>
          </section>

          <section>
            <h2>12. Contact et modifications</h2>
            <p>
              Pour toute question sur vos données, adressez-vous d'abord à votre établissement de
              santé, ou écrivez à e-Keneya à
              <a href="mailto:privacy&#64;bitnesttechs.com">privacy&#64;bitnesttechs.com</a>. Voir
              aussi les <a routerLink="/mentions-legales">mentions légales</a> et les
              <a routerLink="/cgu">conditions générales d'utilisation</a>.
            </p>
            <p>
              BITNEST TECH SARL, RCCM BF-OUA-01-2025-B12-13359, IFU 00281850N, Ouagadougou, Burkina
              Faso.
            </p>
            <p>
              Cette politique peut évoluer, notamment après sa relecture juridique et les décisions
              de l'ARCOD. La date de mise à jour figure en haut de la page ; toute modification
              importante vous est signalée dans l'application.
            </p>
          </section>
        } @else {
          <section>
            <h2>1. Who we are</h2>
            <p>
              e-Keneya is a digital hospital management platform for clinics and health facilities
              in Burkina Faso. It brings together the patient record, care, the laboratory, imaging,
              the pharmacy and billing, plus a patient portal and mobile apps through which patients
              read their record. e-Keneya is operated by the company BITNEST TECH SARL.
            </p>
            <p>
              This policy explains which personal data is processed, why, by whom, for how long, and
              how to exercise your rights. It applies to the e-Keneya web portal and to the e-Keneya
              mobile apps, which use the same service. The French version is the reference text.
            </p>
          </section>

          <section>
            <h2>2. Who is responsible for your data</h2>
            <ul>
              <li>
                <strong>The health facility</strong> that treats you (clinic, hospital, practice) is
                the <strong>controller</strong> of your medical record, your billing and its staff's
                access. It decides how this data is used.
              </li>
              <li>
                <strong>e-Keneya (BITNEST TECH SARL)</strong> acts as the facility's
                <strong>processor</strong> for these records. It hosts and maintains them, only on
                the facility's instructions, under a written agreement (article 10 of law n°
                037-2026/ALP).
              </li>
              <li>
                e-Keneya is the <strong>controller</strong> of its own processing, namely the
                patient portal and mobile app accounts, the technical monitoring of the platform,
                the management of its client facilities and its information website.
              </li>
            </ul>
          </section>

          <section>
            <h2>3. The data we process</h2>
            <ul>
              <li>
                <strong>Identity and contact details</strong> such as name, date of birth, sex,
                phone, e-mail, address, emergency contact and identification photo.
              </li>
              <li>
                <strong>Health data</strong> such as consultations, diagnoses, allergies, vital
                signs, prescriptions and dispensing, laboratory results, imaging and reports,
                hospital stays, nursing care, pregnancy and delivery follow-up, immunisations,
                consents to care, documents and medical images.
              </li>
              <li>
                <strong>Administrative and financial data</strong> such as the record number, the
                insurer or mutual and policy number, invoices and payments.
              </li>
              <li>
                <strong>Account data</strong> such as your username, your password (stored hashed,
                never readable), notification preferences, sharing choices, messages exchanged with
                the care team and documents you upload.
              </li>
              <li>
                <strong>Technical and security data</strong> such as the log of sign-ins and record
                views (who, when, which action), IP address and browser type.
              </li>
              <li>
                <strong>Data about facility staff</strong> such as identity, job, professional
                registration number, rosters and assignments.
              </li>
            </ul>
          </section>

          <section>
            <h2>4. Why, and on what legal basis</h2>
            <table>
              <thead>
                <tr>
                  <th scope="col">Purpose</th>
                  <th scope="col">Legal basis (law n° 037-2026/ALP)</th>
                </tr>
              </thead>
              <tbody>
                <tr>
                  <td>Diagnosis, care, continuity of care, management of the health service</td>
                  <td>
                    Care by health professionals bound by secrecy (art. 11), and in an emergency the
                    protection of vital interests
                  </td>
                </tr>
                <tr>
                  <td>Billing, payment, cover by the insurer or mutual</td>
                  <td>Performance of the care contract and legal accounting duties (art. 11)</td>
                </tr>
                <tr>
                  <td>Patient portal and mobile app account</td>
                  <td>Contract (terms of use) and your consent</td>
                </tr>
                <tr>
                  <td>
                    Sharing your record with another facility, sending a prescription to the
                    pharmacy of your choice by SMS
                  </td>
                  <td>Your express consent, which you can withdraw</td>
                </tr>
                <tr>
                  <td>Verification codes, appointment reminders, "result available" notices</td>
                  <td>Account security and care. These messages contain no medical information</td>
                </tr>
                <tr>
                  <td>Access tracing, security, technical monitoring</td>
                  <td>Security obligation (art. 23 and 31)</td>
                </tr>
              </tbody>
            </table>
            <p>
              Your data is <strong>never sold</strong> and never used for advertising. No
              promotional message is sent to you without your prior consent. The platform's clinical
              alerts are aids only. The decision always belongs to the health professional.
            </p>
          </section>

          <section>
            <h2>5. Who can see your data</h2>
            <ul>
              <li>
                <strong>The staff of the facility</strong> that treats you, each according to their
                role (the front desk, for example, does not see clinical notes). Every view of your
                record is logged, and you can see who viewed it from your patient space.
              </li>
              <li>
                <strong>Another facility</strong> where you are registered, only if you have not
                switched off the sharing of your record. In a life-threatening emergency an
                exceptional access can be opened. It is justified, time-limited and reviewed.
              </li>
              <li>
                <strong>Your insurer or mutual</strong>, when it pays the facility directly, and
                only the information needed for cover (identity, member number, billed services and
                amounts).
              </li>
              <li>
                <strong>The pharmacy of your choice</strong>, if you agree that a prescription be
                sent to it. It receives a reference code and the medicine, never your name or
                diagnosis. Sensitive medicines are never sent by SMS.
              </li>
              <li>
                <strong>e-Keneya's technical providers</strong>, acting on its instructions and
                bound by confidentiality, for hosting, sending SMS (a telephone operator), sending
                e-mail (an e-mail provider) and technical monitoring.
              </li>
              <li>
                <strong>Public authorities</strong>, when the law requires it (for example public
                health reporting, as statistics without identity).
              </li>
            </ul>
          </section>

          <section>
            <h2>6. Hosting and transfers outside Burkina Faso</h2>
            <p>
              The platform is hosted by cloud providers whose data centres are outside Burkina Faso,
              notably in the United States. Some SMS, e-mail and technical monitoring providers are
              also located abroad.
            </p>
            <p>
              Law n° 037-2026/ALP provides that identifiable health data is hosted in the national
              territory unless an exemption is granted (art. 43), and that any transfer abroad needs
              the prior authorisation of the data protection authority (art. 37 and 46). Patient
              data is hosted outside Burkina Faso only with these authorisations. Failing them, it
              will be hosted in Burkina Faso. Exchanges are encrypted, and the logs sent abroad for
              monitoring contain neither names nor clinical content.
            </p>
          </section>

          <section>
            <h2>7. How long data is kept</h2>
            <p>
              Data is kept only as long as its purpose requires. As no Burkinabe text sets a period,
              e-Keneya uses the following reference periods, which the facility may adapt where a
              rule requires it.
            </p>
            <ul>
              <li>
                Medical record, 10 years after the last contact with the facility (for a minor,
                until 10 years after coming of age).
              </li>
              <li>Accounting records and invoices, 10 years.</li>
              <li>Access and security log, 6 years.</li>
              <li>
                Patient portal account, while in use, then deactivated after 3 years without
                sign-in.
              </li>
              <li>One-time verification codes, a few minutes.</li>
            </ul>
            <p>
              The medical record cannot be erased before the end of its retention period.
              Non-medical data (account, contacts, preferences) can be erased at your request.
            </p>
          </section>

          <section>
            <h2>8. Security</h2>
            <p>
              e-Keneya and the facilities apply technical and organisational measures suited to
              health data. Exchanges are encrypted, the most sensitive information is encrypted,
              passwords are hashed, administration accounts use two-factor authentication, access is
              limited by role and by facility, access is logged, backups are made regularly, and
              staff are bound by professional secrecy. If a data breach creates a risk, the facility
              informs the data protection authority within 48 hours and tells you if the risk is
              high. e-Keneya alerts the facility without delay.
            </p>
          </section>

          <section>
            <h2>9. Minors</h2>
            <p>
              The age of majority is 18. A parent or legal representative exercises a minor's right
              of access (art. 14). On the portal and the apps the following applies.
            </p>
            <ul>
              <li>
                <strong>Under 13</strong> - no personal account. The child's record is followed by a
                parent or legal guardian.
              </li>
              <li>
                <strong>Aged 13 and 14</strong> - a read-only personal account can be opened at the
                front desk with a parent. The teenager can neither grant access nor change sharing
                or consents.
              </li>
              <li>
                <strong>Aged 15 to 17</strong> - a personal account. The teenager may alone switch
                sharing off and withdraw consent to SMS and e-mail. Any new access granted to
                someone else, and switching sharing back on, need a parent's approval.
              </li>
              <li>
                <strong>At 18</strong> - links with parents, and the access they had granted, end
                automatically.
              </li>
            </ul>
            <p>
              Sensitive information (HIV, sexually transmitted infections, pregnancy, contraception,
              sexual violence, mental health, addiction) is never shown to proxies, whether parents,
              guardians or relatives.
            </p>
          </section>

          <section>
            <h2>10. Your rights</h2>
            <p>Under law n° 037-2026/ALP you have the following rights.</p>
            <ul>
              <li>To be informed of how your data is used (art. 13).</li>
              <li>To access your data and obtain a copy (art. 14).</li>
              <li>To know the logic of a processing that concerns you (art. 15).</li>
              <li>To object, on legitimate grounds (art. 16).</li>
              <li>To have your data corrected or erased (art. 17).</li>
              <li>To data portability (art. 19).</li>
              <li>
                To withdraw a consent at any time (sharing, SMS, e-mail), without affecting what was
                done before.
              </li>
              <li>
                In medical matters, to object to your relatives accessing your record after your
                death, unless your heirs have a legitimate interest (art. 14).
              </li>
            </ul>
            <p>
              <strong>How to exercise them.</strong> From your patient space ("Access or correct my
              record"), at the front desk or records office of your health facility, or by writing
              to e-Keneya at
              <a href="mailto:privacy&#64;bitnesttechs.com">privacy&#64;bitnesttechs.com</a>. Proof
              of identity may be requested. An access request is answered within 30 days, a
              correction request within two months at most.
            </p>
            <p>
              <strong>Complaints.</strong> You can refer the matter to the ARCOD (Autorité de
              régulation de la communication et du traitement des données à caractère personnel),
              the Burkinabe data protection authority that succeeded the CIL (Commission de
              l'informatique et des libertés).
            </p>
          </section>

          <section>
            <h2>11. Browser and mobile apps</h2>
            <p>
              The portal stores in your browser what it needs to work (sign-in session, chosen
              language). It uses no advertising cookies. Technical performance and error
              measurements are collected after identifiers are removed. The e-Keneya mobile apps use
              the same service, the same data and the same privacy policy as the web portal.
            </p>
          </section>

          <section>
            <h2>12. Contact and changes</h2>
            <p>
              For any question about your data, contact your health facility first, or write to
              e-Keneya at
              <a href="mailto:privacy&#64;bitnesttechs.com">privacy&#64;bitnesttechs.com</a>. See
              also the <a routerLink="/mentions-legales">legal notice</a> and the
              <a routerLink="/cgu">terms of use</a>.
            </p>
            <p>
              BITNEST TECH SARL, RCCM BF-OUA-01-2025-B12-13359, IFU 00281850N, Ouagadougou, Burkina
              Faso.
            </p>
            <p>
              This policy may change, in particular after its legal review and decisions of the
              ARCOD. The date of the last update is shown at the top of the page, and any
              significant change is announced in the application.
            </p>
          </section>
        }
      </app-legal-page>
    </main>
  `,
})
export class PrivacyPolicyComponent {
  protected readonly lang = signal(initialLegalLang());
}
