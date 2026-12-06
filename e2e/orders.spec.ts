import { expect, test, type Page } from '@playwright/test';

const api = 'http://localhost:8081/api/orders';
const alice = {name: 'alice', password: 'Alice-demo-42'};
const bob = {name: 'bob', password: 'Bob-demo-42'};

async function credentials(page: Page, user = alice) {
  const name = page.locator('#username');
  await expect(page.locator('#password')).toBeVisible();
  if (await name.isVisible() && await name.isEditable()) await name.fill(user.name);
  await page.locator('#password').fill(user.password);
  await page.locator('#kc-login').click({noWaitAfter: true});
}

async function login(page: Page, user = alice) {
  await page.goto('/');
  await page.getByRole('button', {name: 'Se connecter'}).click();
  await credentials(page, user);
  await expect(page.getByRole('button', {name: 'Acheter Airbus'})).toBeVisible();
}

async function openDraft(page: Page) {
  await page.getByRole('button', {name: 'Acheter Airbus'}).click();
  await page.getByLabel('Quantité', {exact: true}).fill('7');
  await page.getByLabel('Type d’ordre').selectOption('LIMIT');
  await page.getByLabel('Prix limite').fill('151.50');
}

async function prepare(page: Page) {
  const prepared = page.waitForResponse(r => r.url() === api + '/prepare' && r.request().method() === 'POST');
  const popup = page.context().waitForEvent('page');
  await page.getByRole('button', {name: 'Valider', exact: true}).click();
  const response = await prepared;
  expect(response.status()).toBe(201);
  return {popup: await popup, order: await response.json() as {orderId: string; authorizationUrl: string},
    headers: {authorization: (await response.request().allHeaders()).authorization}};
}

function status(page: Page, orderId: string, headers: Record<string, string>) {
  return page.request.get(api + '/' + orderId + '/status', {headers});
}

async function interceptCallback(page: Page) {
  let capture!: (url: string) => void;
  const pending = new Promise<string>(resolve => { capture = resolve; });
  await page.context().route('**/login-actions/authenticate?**', async route => {
    if (route.request().method() !== 'POST') {
      await route.continue();
      return;
    }
    const response = await route.fetch({maxRedirects: 0});
    const location = response.headers().location;
    if (location?.startsWith('http://localhost:8081/reauth/callback?')) {
      capture(location);
      await route.fulfill({status: 200, body: 'Callback pris en charge par le test'});
    } else {
      await route.fulfill({response});
    }
  });
  return {pending};
}

test('connexion initiale, préparation, deux ressaisies et conservation de l’ordre', async ({page}) => {
  await login(page);
  await page.evaluate(() => { document.documentElement.dataset['pocDocument'] = 'kept'; });
  for (let pass = 0; pass < 2; pass++) {
    await openDraft(page);
    const {popup, order, headers} = await prepare(page);
    const before = await (await status(page, order.orderId, headers)).json();
    expect(before.status).toBe('PENDING_AUTHENTICATION');
    expect(before.submittedAt).toBeNull();
    await expect(popup.locator('#password')).toBeVisible();
    expect(await popup.evaluate(() => window.opener === null)).toBe(true);
    await expect(page.getByLabel('Quantité', {exact: true})).toBeDisabled();
    await expect(popup.locator('#username')).toHaveValue(alice.name);
    await popup.locator('#password').fill(alice.password);
    await popup.locator('#kc-login').click();
    await expect(page.getByRole('status')).toHaveText('Ordre transmis');
    await expect(page.getByLabel('Quantité', {exact: true})).toHaveValue('7');
    await expect(page.getByLabel('Prix limite')).toHaveValue('151.50');
    expect(await page.evaluate(() => document.documentElement.dataset['pocDocument'])).toBe('kept');
    await expect.poll(() => popup.isClosed()).toBe(true);
    await page.getByRole('button', {name: 'Fermer', exact: true}).click();
  }
});

test('mot de passe incorrect puis fermeture manuelle de la popup', async ({page}) => {
  await login(page);
  await openDraft(page);
  const {popup, order, headers} = await prepare(page);
  await credentials(popup, {...alice, password: 'mot-de-passe-invalide'});
  await expect(popup.getByText(/Invalid username or password/i)).toBeVisible();
  expect((await (await status(page, order.orderId, headers)).json()).submittedAt).toBeNull();
  await popup.close();
  await expect(page.getByRole('status')).toHaveText('Ordre annulé');
  expect((await (await status(page, order.orderId, headers)).json()).submittedAt).toBeNull();
});

test('popup bloquée et clics répétés', async ({page}) => {
  await login(page);
  await openDraft(page);
  await page.evaluate(() => {
    const original = window.open;
    window.open = () => {
      window.open = original;
      return null;
    };
  });
  await page.getByRole('button', {name: 'Valider', exact: true}).click();
  await expect(page.getByRole('status')).toContainText('fenêtres contextuelles');
  let preparations = 0;
  page.on('request', request => {
    if (request.url() === api + '/prepare' && request.method() === 'POST') preparations++;
  });
  const result = await prepare(page);
  await page.getByRole('button', {name: 'Valider', exact: true}).evaluate(button => {
    (button as HTMLButtonElement).click();
    (button as HTMLButtonElement).click();
  });
  await credentials(result.popup);
  await expect(page.getByRole('status')).toHaveText('Ordre transmis');
  expect(preparations).toBe(1);
});

test('Bob ne valide pas l’ordre d’Alice et ne peut ni le lire ni l’annuler', async ({page, browser}) => {
  await login(page);
  await openDraft(page);
  const {popup, order, headers} = await prepare(page);
  const context = await browser.newContext();
  try {
    const bobPage = await context.newPage();
    await bobPage.goto(order.authorizationUrl);
    await credentials(bobPage, bob);
    await expect(page.getByRole('status')).toHaveText('Validation refusée');
    const refused = await (await status(page, order.orderId, headers)).json();
    expect(refused.identityOk).toBe(false);
    expect(refused.submittedAt).toBeNull();
    if (!popup.isClosed()) await popup.close();
    await context.clearCookies();
    await login(bobPage, bob);
    await openDraft(bobPage);
    const bobOrder = await prepare(bobPage);
    expect((await status(bobPage, order.orderId, bobOrder.headers)).status()).toBe(404);
    expect((await bobPage.request.post(api + '/' + order.orderId + '/cancel', {headers: bobOrder.headers})).status()).toBe(404);
    const orders = await (await bobPage.request.get(api, {headers: bobOrder.headers})).json();
    expect(orders.some((item: {orderId: string}) => item.orderId === order.orderId)).toBe(false);
    await bobOrder.popup.close();
    await expect(bobPage.getByRole('status')).toHaveText('Ordre annulé');
  } finally {
    await context.close();
  }
});

test('paramètres de fraîcheur absents avec un SSO déjà actif', async ({page}) => {
  await login(page);
  await openDraft(page);
  await page.context().route('**/protocol/openid-connect/auth?*', async route => {
    const url = new URL(route.request().url());
    if (url.searchParams.get('client_id') === 'brokerage-validation') {
      url.searchParams.delete('max_age');
      url.searchParams.delete('prompt');
    }
    await route.continue({url: url.toString()});
  });
  const {popup, order, headers} = await prepare(page);
  await expect(popup.locator('#password')).toBeVisible();
  expect((await (await status(page, order.orderId, headers)).json()).status).toBe('PENDING_AUTHENTICATION');
  await credentials(popup);
  await expect(page.getByRole('status')).toHaveText('Ordre transmis');
});

test('state inconnu, callbacks concurrents et rejeu', async ({page}) => {
  await login(page);
  await openDraft(page);
  const {pending} = await interceptCallback(page);
  const {popup, order, headers} = await prepare(page);
  const unknown = await page.request.get('http://localhost:8081/reauth/callback', {
    params: {state: 'x'.repeat(43), error: 'access_denied'},
  });
  expect(await unknown.text()).toContain('Validation refusée.');
  await credentials(popup);
  const url = await pending;
  const responses = await Promise.all([page.request.get(url), page.request.get(url)]);
  const texts = await Promise.all(responses.map(response => response.text()));
  expect(texts.filter(text => text.includes('Validation réussie.'))).toHaveLength(1);
  expect(await (await page.request.get(url)).text()).toContain('Validation refusée.');
  await expect(page.getByRole('status')).toHaveText('Ordre transmis');
  expect((await (await status(page, order.orderId, headers)).json()).status).toBe('SUBMITTED');
  const cancel = await page.request.post(api + '/' + order.orderId + '/cancel', {headers});
  expect((await cancel.json()).status).toBe('SUBMITTED');
});

test('annulation concurrente avec le callback', async ({page}) => {
  await login(page);
  await openDraft(page);
  const {pending} = await interceptCallback(page);
  const {popup, order, headers} = await prepare(page);
  await credentials(popup);
  const url = await pending;
  const [cancel, validation] = await Promise.all([
    page.request.post(api + '/' + order.orderId + '/cancel', {headers}),
    page.request.get(url),
  ]);
  const result = await (await status(page, order.orderId, headers)).json();
  expect(['CANCELLED', 'SUBMITTED']).toContain(result.status);
  expect((await cancel.json()).status).toBe(result.status);
  expect((await validation.text()).includes('Validation réussie.')).toBe(result.status === 'SUBMITTED');
  expect(result.submittedAt !== null).toBe(result.status === 'SUBMITTED');
});

test('expiration du jeton Angular pendant la validation et expiration de l’ordre', async ({page}) => {
  test.setTimeout(155_000);
  await login(page);
  await openDraft(page);
  const {popup, order, headers} = await prepare(page);
  const created = await (await status(page, order.orderId, headers)).json();
  await expect(page.getByRole('status')).toContainText('Le jeton de session a expiré', {timeout: 74_000});
  await expect(page.getByLabel('Quantité', {exact: true})).toHaveValue('7');
  await expect(popup.locator('#password')).toBeVisible();
  await new Promise(resolve => setTimeout(resolve, Math.max(0, Date.parse(created.expiresAt) - Date.now() + 200)));
  await page.getByRole('button', {name: 'Reprendre le suivi'}).click();
  await expect(page.getByRole('status')).toHaveText('Validation expirée');
  await expect(page.getByLabel('Prix limite')).toHaveValue('151.50');
  const {pending} = await interceptCallback(page);
  const reauth = popup.isClosed() ? await page.context().newPage() : popup;
  if (reauth !== popup) await reauth.goto(order.authorizationUrl);
  await credentials(reauth);
  const expired = await page.request.get(await pending);
  expect(await expired.text()).toContain('Validation expirée.');
});

test('fin de session Keycloak pendant un ordre en attente', async ({page}) => {
  test.setTimeout(85_000);
  await login(page);
  await openDraft(page);
  const {popup} = await prepare(page);
  const logout = await page.context().newPage();
  await logout.goto('http://localhost:8080/realms/brokerage/protocol/openid-connect/logout');
  await logout.locator('#kc-logout').click();
  await expect(page.getByRole('status')).toContainText('Le jeton de session a expiré', {timeout: 74_000});
  await page.getByRole('button', {name: 'Reprendre le suivi'}).click();
  await expect(page.getByRole('status')).toContainText('La session Keycloak a pris fin');
  await expect(page.getByLabel('Quantité', {exact: true})).toHaveValue('7');
  await expect(page.getByRole('button', {name: 'Se reconnecter'})).toBeVisible();
  expect(new URL(page.url()).origin).toBe('http://localhost:4200');
  if (!popup.isClosed()) await popup.close();
});
