import { CurrencyPipe, DatePipe, registerLocaleData } from '@angular/common';
import fr from '@angular/common/locales/fr';
import { LOCALE_ID, ChangeDetectorRef, Component, inject, OnInit, provideZonelessChangeDetection } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatExpansionModule } from '@angular/material/expansion';
import { MatSidenavModule } from '@angular/material/sidenav';
import { bootstrapApplication } from '@angular/platform-browser';
import Keycloak from 'keycloak-js';

type Security = { symbol: string; name: string; quote: number; held: number };
type OrderStatus = 'PENDING_AUTHENTICATION' | 'AUTHENTICATED' | 'SUBMITTING' | 'SUBMITTED'
  | 'REJECTED' | 'CANCELLED' | 'EXPIRED';
type OrderView = {
  orderId: string;
  status: OrderStatus;
  createdAt: string;
  callbackAt: string | null;
  authTime: string | null;
  acr: string | null;
  identityOk: boolean | null;
  nonceOk: boolean | null;
  freshnessOk: boolean | null;
  submittedAt: string | null;
};

const messages: Record<OrderStatus, string> = {
  PENDING_AUTHENTICATION: 'Validation en cours',
  AUTHENTICATED: 'Authentification vérifiée',
  SUBMITTING: 'Transmission en cours',
  SUBMITTED: 'Ordre transmis',
  REJECTED: 'Validation refusée',
  CANCELLED: 'Ordre annulé',
  EXPIRED: 'Validation expirée',
};
const active = new Set<OrderStatus>(['PENDING_AUTHENTICATION', 'AUTHENTICATED', 'SUBMITTING']);

class ApiError extends Error {
  constructor(readonly status: number) { super(String(status)); }
}

@Component({
  selector: 'brokerage-app',
  imports: [CurrencyPipe, DatePipe, FormsModule, MatButtonModule, MatExpansionModule, MatSidenavModule],
  templateUrl: './portfolio.html',
})
class Portfolio implements OnInit {
  private readonly change = inject(ChangeDetectorRef);
  private readonly auth = new Keycloak({url: 'http://localhost:8080', realm: 'brokerage', clientId: 'brokerage-web'});
  private popup: Window | null = null;
  readonly assets: Security[] = [
    {symbol: 'AIR', name: 'Airbus', quote: 168.40, held: 12},
    {symbol: 'TTE', name: 'TotalEnergies', quote: 57.20, held: 34},
    {symbol: 'MC', name: 'LVMH', quote: 512.80, held: 6},
    {symbol: 'ACA', name: 'Crédit Agricole', quote: 16.30, held: 80},
  ];
  ready = false;
  user?: string;
  selected?: Security;
  account = 'CTO-001';
  quantity: number | null = 1;
  type: 'MARKET' | 'LIMIT' = 'MARKET';
  limitPrice: number | null = null;
  preparing = false;
  sessionExpired = false;
  reconnectRequired = false;
  popupNeedsClosing = false;
  orderId?: string;
  order?: OrderView;
  message = '';

  async ngOnInit() {
    try {
      await this.auth.init({pkceMethod: 'S256', checkLoginIframe: false});
      this.user = this.auth.tokenParsed?.['preferred_username'];
    } catch {
      this.message = 'Impossible de contacter Keycloak.';
    } finally {
      this.ready = true;
      this.change.markForCheck();
    }
  }

  login() {
    return this.auth.login({redirectUri: location.origin + '/'});
  }

  choose(asset: Security) {
    this.selected = asset;
    this.account = 'CTO-001';
    this.quantity = 1;
    this.type = 'MARKET';
    this.limitPrice = null;
    this.orderId = undefined;
    this.order = undefined;
    this.popupNeedsClosing = false;
    this.message = '';
  }

  get locked() { return this.preparing || this.orderId !== undefined; }
  get estimate() {
    return (this.quantity ?? 0) * (this.type === 'LIMIT' ? this.limitPrice ?? 0 : this.selected?.quote ?? 0);
  }
  get submittable() {
    return this.quantity !== null && Number.isInteger(this.quantity) && this.quantity >= 1
      && this.quantity <= 100000 && (this.type === 'MARKET' ||
        (this.limitPrice !== null && this.limitPrice >= 0.01 && this.limitPrice <= 9999999999.99
          && Math.abs(this.limitPrice * 100 - Math.round(this.limitPrice * 100)) < 0.001));
  }

  dismiss() {
    if (!this.preparing && (!this.orderId || (this.order && !active.has(this.order.status)))) {
      this.selected = undefined;
    }
  }

  async validate() {
    if (!this.selected || this.locked || !this.submittable) return;
    this.popup = window.open('about:blank', '_blank', 'popup,width=520,height=720');
    if (!this.popup) {
      this.message = 'Autorisez les fenêtres contextuelles pour valider cet ordre.';
      return;
    }
    this.popup.opener = null;
    this.preparing = true;
    this.message = 'Validation en cours';
    try {
      await this.auth.updateToken(10);
      const prepared = await this.api<{orderId: string; authorizationUrl: string}>('/prepare', {
        method: 'POST',
        body: JSON.stringify({account: this.account, symbol: this.selected.symbol, side: 'BUY',
          quantity: this.quantity, type: this.type, limitPrice: this.type === 'LIMIT' ? this.limitPrice : null}),
      });
      this.orderId = prepared.orderId;
      if (!this.popup.closed) this.popup.location.replace(prepared.authorizationUrl);
      this.preparing = false;
      this.change.markForCheck();
      await this.follow();
    } catch {
      this.popup?.close();
      this.message = 'La préparation de l’ordre a échoué.';
    } finally {
      this.preparing = false;
      this.change.markForCheck();
    }
  }

  async resume() {
    if (!this.sessionExpired || this.reconnectRequired) return;
    this.sessionExpired = false;
    try {
      await this.auth.updateToken(-1);
    } catch {
      this.sessionExpired = true;
      this.reconnectRequired = true;
      this.message = 'La session Keycloak a pris fin. Reconnectez-vous pour accéder au portefeuille.';
      this.change.markForCheck();
      return;
    }
    await this.follow();
  }

  private async follow() {
    while (true) {
      try {
        this.order = await this.api<OrderView>('/' + this.orderId + '/status');
        if (this.order.status === 'PENDING_AUTHENTICATION' && !this.order.callbackAt && this.popup?.closed) {
          this.order = await this.api<OrderView>('/' + this.orderId + '/cancel', {method: 'POST'});
        }
        this.message = messages[this.order.status];
        if (!active.has(this.order.status)) {
          this.popup?.close();
          this.popupNeedsClosing = this.popup !== null && !this.popup.closed;
          this.change.markForCheck();
          return;
        }
      } catch (error) {
        if (error instanceof ApiError && error.status === 401) {
          this.sessionExpired = true;
          this.message = 'Le jeton de session a expiré. Reprenez le suivi pour renouveler la session.';
          this.change.markForCheck();
          return;
        }
        this.message = 'Connexion au serveur interrompue. Nouvelle tentative en cours.';
      }
      this.change.markForCheck();
      await new Promise(resolve => setTimeout(resolve, 2000));
    }
  }

  private async api<T>(path: string, options?: RequestInit): Promise<T> {
    const headers: Record<string, string> = {Authorization: 'Bearer ' + this.auth.token};
    if (options?.body) headers['Content-Type'] = 'application/json';
    const response = await fetch('http://localhost:8081/api/orders' + path, {
      signal: AbortSignal.timeout(8000), ...options, headers,
    });
    if (!response.ok) throw new ApiError(response.status);
    return response.json();
  }

  check(value: boolean | null) { return value === null ? '—' : value ? 'Conforme' : 'Refusé'; }
}

registerLocaleData(fr);
bootstrapApplication(Portfolio, {
  providers: [provideZonelessChangeDetection(), {provide: LOCALE_ID, useValue: 'fr'}],
});
