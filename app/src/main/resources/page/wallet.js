'use strict';
// Separate from the card page, because the script of Google runs here.
(() => {
  const $ = id => document.getElementById(id);
  const base = '/pay/' + location.pathname.split('/')[2];
  const say = text => { $('message').textContent = text; };
  const browser = () => ({ language: navigator.language, colorDepth: screen.colorDepth, screenWidth: screen.width, screenHeight: screen.height, timeZoneOffset: new Date().getTimezoneOffset() });
  async function call(path, body) {
    const options = body === undefined ? {} : { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) };
    const response = await fetch(base + path, { ...options, cache: 'no-store', credentials: 'same-origin' });
    const answer = await response.json();
    if (!response.ok) throw Object.assign(new Error(answer.code), { code: answer.code });
    return answer;
  }
  // The card page shows the result, also after a refusal.
  const go = state => location.replace(state.step === 'CHALLENGE' ? base + '/challenge' : state.step === 'METHOD' ? base + '/method' : base);
  const pay = (wallet, token) => call('/wallet', { wallet, token, browser: browser() });
  function failed(error) {
    if (error.code === 'WALLET_REFUSED') say('Банк не прийняв цю картку з гаманця. Спробуйте іншу.');
    else if (error.code === 'TOO_MANY_ATTEMPTS') say('Забагато спроб. Спробуйте пізніше.');
    // The payment may have gone through although the answer was lost; the card page asks for the state.
    else location.replace(base);
  }

  function apple(state) {
    if (!state.wallets.apple || !window.ApplePaySession || !ApplePaySession.canMakePayments()) return false;
    const networks = { VISA: 'visa', MASTERCARD: 'masterCard' };
    $('apple').hidden = false;
    $('apple').addEventListener('click', () => {
      const session = new ApplePaySession(3, {
        countryCode: 'UA', currencyCode: state.currency, merchantCapabilities: ['supports3DS'],
        supportedNetworks: state.wallets.schemes.map(scheme => networks[scheme]), total: { label: state.merchant, amount: state.amount },
      });
      session.onvalidatemerchant = () => call('/apple-session', {}).then(answer => session.completeMerchantValidation(answer))
        .catch(() => { session.abort(); say('Apple Pay зараз недоступний. Оплатіть карткою.'); });
      session.onpaymentauthorized = event => pay('APPLE_PAY', JSON.stringify(event.payment.token)).then(result => {
        session.completePayment({ status: result.step === 'OPEN' || result.step === 'CLOSED' ? ApplePaySession.STATUS_FAILURE : ApplePaySession.STATUS_SUCCESS });
        go(result);
      }).catch(error => { session.completePayment({ status: ApplePaySession.STATUS_FAILURE }); failed(error); });
      session.begin();
    });
    return true;
  }

  async function google(state) {
    const settings = state.wallets.google;
    if (!settings) return false;
    await new Promise((resolve, reject) => {
      const script = document.createElement('script');
      script.src = 'https://pay.google.com/gp/p/js/pay.js'; script.onload = resolve; script.onerror = reject;
      document.head.append(script);
    });
    const client = new window.google.payments.api.PaymentsClient({ environment: settings.environment });
    const card = { type: 'CARD', parameters: { allowedAuthMethods: ['PAN_ONLY', 'CRYPTOGRAM_3DS'], allowedCardNetworks: state.wallets.schemes } };
    const version = { apiVersion: 2, apiVersionMinor: 0 };
    if (!(await client.isReadyToPay({ ...version, allowedPaymentMethods: [card] })).result) return false;
    const request = {
      ...version,
      allowedPaymentMethods: [{ ...card, tokenizationSpecification: { type: 'PAYMENT_GATEWAY', parameters: { gateway: settings.gateway, gatewayMerchantId: settings.gatewayMerchantId } } }],
      merchantInfo: { merchantName: state.merchant, ...(settings.merchantId ? { merchantId: settings.merchantId } : {}) },
      transactionInfo: { totalPriceStatus: 'FINAL', totalPrice: state.amount, currencyCode: state.currency, countryCode: 'UA' },
    };
    $('google').append(client.createButton({
      buttonType: 'pay', buttonSizeMode: 'fill', buttonLocale: 'uk', allowedPaymentMethods: [card],
      onClick: () => client.loadPaymentData(request).then(data => {
        say('Перевіряємо картку…');
        return pay('GOOGLE_PAY', data.paymentMethodData.tokenizationData.token).then(go);
      }).catch(error => { if (error.statusCode !== 'CANCELED') failed(error); }),
    }));
    return true;
  }

  $('back').href = base; $('back').hidden = false;
  call('/state').then(async state => {
    if (state.step !== 'OPEN' || !state.wallets) { location.replace(base); return; }
    $('order').hidden = false;
    $('merchant').textContent = state.merchant;
    $('amount').textContent = new Intl.NumberFormat('uk-UA', { style: 'currency', currency: state.currency }).format(state.amount);
    $('description').textContent = state.description;
    const shown = await Promise.all([apple(state), google(state).catch(() => false)]);
    say(shown.some(Boolean) ? '' : 'На цьому пристрої немає Apple Pay чи Google Pay. Оплатіть карткою.');
  }).catch(() => say('Немає зв\'язку. Оновіть сторінку.'));
})();
