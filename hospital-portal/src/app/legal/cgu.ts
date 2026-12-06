import { ChangeDetectionStrategy, Component, signal } from '@angular/core';
import { RouterLink } from '@angular/router';

import { LegalPageComponent } from './legal-page';
import { initialLegalLang } from './legal-lang';

/**
 * QA D6402 (r94): the public « conditions générales d'utilisation » of
 * e-Keneya (portal and mobile apps). Provisional, pending legal review.
 */
@Component({
  selector: 'app-cgu',
  standalone: true,
  imports: [LegalPageComponent, RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <main>
      <app-legal-page
        [(lang)]="lang"
        titleFr="Conditions générales d'utilisation"
        titleEn="Terms of use"
      >
        @if (lang() === 'fr') {
          <section>
            <h2>1. Objet</h2>
            <p>
              Les présentes conditions encadrent l'utilisation de la plateforme e-Keneya (portail
              web et applications mobiles), exploitée par la société BITNEST TECH, par le personnel
              des établissements de santé et par les patients. Utiliser la plateforme vaut
              acceptation de ces conditions.
            </p>
          </section>

          <section>
            <h2>2. Le service</h2>
            <p>
              e-Keneya permet aux établissements de santé de tenir le dossier de leurs patients et
              d'organiser les soins, et aux patients de consulter leur dossier, leurs rendez-vous,
              leurs résultats et leurs factures, et d'échanger avec leur équipe soignante.
              L'établissement reste seul responsable des soins et du contenu du dossier médical.
            </p>
          </section>

          <section>
            <h2>3. Accès et compte</h2>
            <ul>
              <li>
                Les comptes du personnel sont créés par l'établissement, qui attribue à chacun un
                rôle limité à ses fonctions.
              </li>
              <li>
                Un patient ouvre son compte par inscription ou à l'accueil de son établissement ; le
                compte est activé après vérification par un code envoyé par SMS ou par courriel.
              </li>
              <li>
                Un compte est strictement personnel. Vous gardez vos identifiants secrets et nous
                signalez sans délai toute utilisation que vous n'avez pas faite. La double
                authentification est obligatoire pour certains comptes.
              </li>
              <li>
                Les comptes des mineurs suivent les règles de la
                <a routerLink="/privacy-policy">politique de confidentialité</a> (section 9) : pas
                de compte avant 13 ans, lecture seule à 13 et 14 ans, accord d'un parent pour tout
                nouvel accès de 15 à 17 ans.
              </li>
            </ul>
          </section>

          <section>
            <h2>4. Vos engagements</h2>
            <ul>
              <li>fournir des informations exactes et les tenir à jour ;</li>
              <li>
                ne consulter que les dossiers auxquels vous avez droit, et ne jamais tenter
                d'accéder aux données d'une autre personne ;
              </li>
              <li>ne pas perturber le fonctionnement ou la sécurité de la plateforme ;</li>
              <li>ne pas déposer de contenu illicite, injurieux ou sans rapport avec les soins.</li>
            </ul>
          </section>

          <section>
            <h2>5. Engagements du personnel de santé</h2>
            <p>
              Le personnel des établissements est tenu au secret professionnel. Il n'accède à un
              dossier que pour la prise en charge du patient et dans la limite de son rôle. Chaque
              accès est enregistré ; un accès d'urgence exceptionnel doit être justifié et fait
              l'objet d'un contrôle.
            </p>
          </section>

          <section>
            <h2>6. Ce que le service n'est pas</h2>
            <p>
              La plateforme ne remplace pas une consultation. Les alertes et aides à la décision
              qu'elle affiche sont indicatives : la décision appartient toujours au professionnel de
              santé. La messagerie n'est pas faite pour les urgences :
              <strong
                >en cas d'urgence, appelez les services d'urgence ou rendez-vous dans
                l'établissement de santé le plus proche.</strong
              >
            </p>
          </section>

          <section>
            <h2>7. Disponibilité</h2>
            <p>
              e-Keneya s'efforce de rendre le service accessible en permanence, sans pouvoir le
              garantir : des opérations de maintenance ou des incidents peuvent l'interrompre. Les
              établissements disposent d'une procédure de continuité des soins en cas
              d'indisponibilité.
            </p>
          </section>

          <section>
            <h2>8. Responsabilité</h2>
            <p>
              L'établissement de santé répond des soins et des informations médicales qu'il saisit.
              e-Keneya répond du fonctionnement de la plateforme dans les limites prévues par la
              loi. Chaque utilisateur répond de l'usage fait avec ses identifiants.
            </p>
          </section>

          <section>
            <h2>9. Données personnelles</h2>
            <p>
              Le traitement de vos données est décrit dans la
              <a routerLink="/privacy-policy">politique de confidentialité</a>.
            </p>
          </section>

          <section>
            <h2>10. Suspension et clôture</h2>
            <p>
              Un compte peut être suspendu en cas d'utilisation contraire aux présentes conditions
              ou de risque pour la sécurité. Vous pouvez demander la clôture de votre compte à tout
              moment ; votre dossier médical reste conservé par l'établissement pendant la durée
              prévue.
            </p>
          </section>

          <section>
            <h2>11. Modification des conditions</h2>
            <p>
              Ces conditions peuvent évoluer. La date de mise à jour figure en haut de la page ;
              toute modification importante est signalée dans l'application.
            </p>
          </section>

          <section>
            <h2>12. Droit applicable et litiges</h2>
            <p>
              Ces conditions sont régies par le droit du Burkina Faso. En cas de désaccord, une
              solution amiable est recherchée en premier lieu ; à défaut, les juridictions
              compétentes du Burkina Faso sont saisies. Voir aussi les
              <a routerLink="/mentions-legales">mentions légales</a>.
            </p>
          </section>
        } @else {
          <section>
            <h2>1. Purpose</h2>
            <p>
              These terms govern the use of the e-Keneya platform (web portal and mobile apps),
              operated by the company BITNEST TECH, by health facility staff and by patients. Using
              the platform means accepting these terms. The French version is the reference text.
            </p>
          </section>

          <section>
            <h2>2. The service</h2>
            <p>
              e-Keneya lets health facilities keep their patients' records and organise care, and
              lets patients read their record, appointments, results and invoices, and exchange
              messages with their care team. The facility alone is responsible for the care and for
              the content of the medical record.
            </p>
          </section>

          <section>
            <h2>3. Access and account</h2>
            <ul>
              <li>
                Staff accounts are created by the facility, which gives each person a role limited
                to their duties.
              </li>
              <li>
                A patient opens an account by registering or at the facility's front desk. The
                account is activated after verification with a code sent by SMS or e-mail.
              </li>
              <li>
                An account is strictly personal. Keep your credentials secret and tell us without
                delay about any use you did not make. Two-factor authentication is mandatory for
                some accounts.
              </li>
              <li>
                Accounts of minors follow the rules of the
                <a routerLink="/privacy-policy">privacy policy</a> (section 9). No account before
                13, read-only at 13 and 14, and a parent's approval for any new access from 15 to
                17.
              </li>
            </ul>
          </section>

          <section>
            <h2>4. Your commitments</h2>
            <ul>
              <li>Provide accurate information and keep it up to date.</li>
              <li>
                Open only the records you are entitled to, and never try to access another person's
                data.
              </li>
              <li>Do not disrupt the operation or the security of the platform.</li>
              <li>Do not upload unlawful or abusive content, or content unrelated to care.</li>
            </ul>
          </section>

          <section>
            <h2>5. Commitments of health staff</h2>
            <p>
              Facility staff are bound by professional secrecy. They open a record only to care for
              the patient and within the limits of their role. Every access is logged. An
              exceptional emergency access must be justified and is reviewed.
            </p>
          </section>

          <section>
            <h2>6. What the service is not</h2>
            <p>
              The platform does not replace a consultation. The alerts and decision aids it shows
              are indicative only. The decision always belongs to the health professional. Messaging
              is not meant for emergencies.
              <strong
                >In an emergency, call the emergency services or go to the nearest health
                facility.</strong
              >
            </p>
          </section>

          <section>
            <h2>7. Availability</h2>
            <p>
              e-Keneya strives to keep the service available at all times but cannot guarantee it.
              Maintenance or incidents may interrupt it. Facilities have a continuity-of-care
              procedure for when the service is unavailable.
            </p>
          </section>

          <section>
            <h2>8. Liability</h2>
            <p>
              The health facility is answerable for the care and for the medical information it
              records. e-Keneya is answerable for the operation of the platform within the limits
              set by law. Each user is answerable for what is done with their credentials.
            </p>
          </section>

          <section>
            <h2>9. Personal data</h2>
            <p>
              How your data is processed is described in the
              <a routerLink="/privacy-policy">privacy policy</a>.
            </p>
          </section>

          <section>
            <h2>10. Suspension and closure</h2>
            <p>
              An account may be suspended if it is used against these terms or creates a security
              risk. You may ask for your account to be closed at any time. Your medical record
              remains kept by the facility for the planned period.
            </p>
          </section>

          <section>
            <h2>11. Changes to these terms</h2>
            <p>
              These terms may change. The date of the last update is shown at the top of the page,
              and any significant change is announced in the application.
            </p>
          </section>

          <section>
            <h2>12. Applicable law and disputes</h2>
            <p>
              These terms are governed by the law of Burkina Faso. In case of disagreement an
              amicable solution is sought first. Failing that, the competent courts of Burkina Faso
              have jurisdiction. See also the <a routerLink="/mentions-legales">legal notice</a>.
            </p>
          </section>
        }
      </app-legal-page>
    </main>
  `,
})
export class CguComponent {
  protected readonly lang = signal(initialLegalLang());
}
