import { ChangeDetectionStrategy, Component, signal } from '@angular/core';
import { RouterLink } from '@angular/router';

import { LegalPageComponent } from './legal-page';
import { initialLegalLang } from './legal-lang';

/**
 * QA D6402 (r94): the public « mentions légales » page (publisher, publication
 * director, host, contact, applicable law), with the company's registration
 * details from its RCCM extract and IFU certificate.
 */
@Component({
  selector: 'app-mentions-legales',
  standalone: true,
  imports: [LegalPageComponent, RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <main>
      <app-legal-page [(lang)]="lang" titleFr="Mentions légales" titleEn="Legal notice">
        @if (lang() === 'fr') {
          <section>
            <h2>1. Éditeur</h2>
            <p>
              La plateforme e-Keneya (portail web et applications mobiles) est éditée et exploitée
              par la société <strong>BITNEST TECH</strong>.
            </p>
            <ul>
              <li>Forme juridique : société à responsabilité limitée (SARL) au capital de 1 000 000 FCFA</li>
              <li>RCCM : BF-OUA-01-2025-B12-13359 (Tribunal de commerce de Ouagadougou)</li>
              <li>IFU : 00281850N</li>
              <li>
                Siège social : Ouagadougou, secteur 24, section TK, lot 20, parcelle 01 —
                09 BP 1555 Ouagadougou 09, Burkina Faso
              </li>
            </ul>
          </section>

          <section>
            <h2>2. Directeur de la publication</h2>
            <p>La gérante de la société BITNEST TECH.</p>
          </section>

          <section>
            <h2>3. Contact</h2>
            <ul>
              <li>
                Courriel :
                <a href="mailto:privacy&#64;bitnesttechs.com">privacy&#64;bitnesttechs.com</a>
              </li>
              <li>Site : e-keneya.com</li>
            </ul>
            <p>
              Pour une question sur vos soins ou votre dossier médical, adressez-vous d'abord à
              votre établissement de santé.
            </p>
          </section>

          <section>
            <h2>4. Hébergement</h2>
            <p>
              Le service est hébergé par Railway Corporation (États-Unis) pour l'application et les
              bases de données, et par Cloudflare, Inc. (États-Unis) pour le réseau de diffusion et
              le stockage des fichiers. Les conditions d'hébergement des données de santé sont
              décrites dans la
              <a routerLink="/privacy-policy">politique de confidentialité</a> (section 6).
            </p>
          </section>

          <section>
            <h2>5. Propriété intellectuelle</h2>
            <p>
              Le nom et le logo e-Keneya, les textes, la présentation et le logiciel de la
              plateforme sont protégés. Toute reproduction ou réutilisation sans autorisation écrite
              de BITNEST TECH est interdite. Les données saisies par un établissement de santé
              restent les siennes ; les données qui vous concernent restent soumises à vos droits.
            </p>
          </section>

          <section>
            <h2>6. Données personnelles</h2>
            <p>
              Le traitement des données personnelles est décrit dans la
              <a routerLink="/privacy-policy">politique de confidentialité</a>, et l'usage du
              service dans les <a routerLink="/cgu">conditions générales d'utilisation</a>.
            </p>
          </section>

          <section>
            <h2>7. Droit applicable</h2>
            <p>
              Ces mentions et l'usage de la plateforme sont régis par le droit du Burkina Faso,
              notamment la loi n° 037-2026/ALP du 3 août 2026 portant protection des personnes à
              l'égard du traitement des données à caractère personnel.
            </p>
          </section>
        } @else {
          <section>
            <h2>1. Publisher</h2>
            <p>
              The e-Keneya platform (web portal and mobile apps) is published and operated by the
              company <strong>BITNEST TECH</strong>.
            </p>
            <ul>
              <li>Legal form: limited liability company (SARL) with a share capital of 1,000,000 FCFA</li>
              <li>RCCM: BF-OUA-01-2025-B12-13359 (Ouagadougou Commercial Court)</li>
              <li>IFU (tax identification number): 00281850N</li>
              <li>
                Registered office: Ouagadougou, sector 24, section TK, lot 20, plot 01 —
                09 BP 1555 Ouagadougou 09, Burkina Faso
              </li>
            </ul>
          </section>

          <section>
            <h2>2. Publication director</h2>
            <p>The manager (gérante) of BITNEST TECH.</p>
          </section>

          <section>
            <h2>3. Contact</h2>
            <ul>
              <li>
                E-mail
                <a href="mailto:privacy&#64;bitnesttechs.com">privacy&#64;bitnesttechs.com</a>
              </li>
              <li>Website e-keneya.com</li>
            </ul>
            <p>
              For a question about your care or your medical record, contact your health facility
              first.
            </p>
          </section>

          <section>
            <h2>4. Hosting</h2>
            <p>
              The service is hosted by Railway Corporation (United States) for the application and
              databases, and by Cloudflare, Inc. (United States) for the delivery network and file
              storage. How health data is hosted is described in the
              <a routerLink="/privacy-policy">privacy policy</a> (section 6).
            </p>
          </section>

          <section>
            <h2>5. Intellectual property</h2>
            <p>
              The e-Keneya name and logo, the texts, the layout and the software of the platform are
              protected. Any reproduction or reuse without BITNEST TECH's written permission is
              prohibited. Data entered by a health facility remains the facility's, and data about
              you remains subject to your rights.
            </p>
          </section>

          <section>
            <h2>6. Personal data</h2>
            <p>
              How personal data is processed is described in the
              <a routerLink="/privacy-policy">privacy policy</a>, and the use of the service in the
              <a routerLink="/cgu">terms of use</a>.
            </p>
          </section>

          <section>
            <h2>7. Applicable law</h2>
            <p>
              This notice and the use of the platform are governed by the law of Burkina Faso, in
              particular law n° 037-2026/ALP of 3 August 2026 on the protection of individuals with
              regard to the processing of personal data. The French version is the reference text.
            </p>
          </section>
        }
      </app-legal-page>
    </main>
  `,
})
export class MentionsLegalesComponent {
  protected readonly lang = signal(initialLegalLang());
}
