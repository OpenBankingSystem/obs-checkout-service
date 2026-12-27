'use strict';
(() => {
  const KEY = 'obs-payment';
  const $ = id => document.getElementById(id);
  const page = document.body.dataset.page;
  const ERRORS = {
    INVALID_CARD_NUMBER: ['Перевірте номер картки.', 'number'],
    INVALID_CARD_EXPIRY: ['Перевірте строк дії картки.', 'expiry'],
    CARD_EXPIRED: ['Строк дії картки минув.', 'expiry'],
    INVALID_CVV: ['Перевірте CVV — три цифри на звороті.', 'cvv'],
    CARD_NOT_SUPPORTED: ['Ця картка не підтримується. Спробуйте іншу.', 'number'],
    PAYMENT_NOT_FOUND: ['Посилання на оплату недійсне.'],
    TOO_MANY_ATTEMPTS: ['Забагато спроб. Спробуйте пізніше або поверніться до магазину.', 'number'],
    CARD_NOT_FOUND: ['Цієї збереженої картки вже немає. Введіть картку.', 'number'],
    CONSENT_REQUIRED: ['Щоб продовжити, дозвольте магазину списувати кошти з картки.', 'save'],
    ANOTHER_BROWSER: ['Підтвердження почалося в іншому браузері. Введіть картку ще раз.'],
  };
  const DECLINES = {
    INSUFFICIENT_FUNDS: 'На картці недостатньо грошей.',
    THREE_D_SECURE_FAILED: 'Банк не підтвердив, що платите саме ви.',
    THREE_D_SECURE_UNAVAILABLE: 'Банк картки зараз не може підтвердити оплату.',
  };
  const browser = () => ({ language: navigator.language, colorDepth: screen.colorDepth, screenWidth: screen.width, screenHeight: screen.height, timeZoneOffset: new Date().getTimezoneOffset() });
  // Sends one hidden field to the issuer, into this window or into a frame.
  function post(url, name, value, target) {
    const form = document.createElement('form');
    form.method = 'post'; form.action = url; form.target = target;
    const field = document.createElement('input');
    field.type = 'hidden'; field.name = name; field.value = value;
    form.append(field); document.body.append(form); form.submit();
  }
  const say = text => { $('message').textContent = text; };
  const show = (id, visible) => { $(id).hidden = !visible; };

  async function call(path, body) {
    const options = body === undefined ? {} : { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) };
    const response = await fetch(path, { ...options, cache: 'no-store', credentials: 'same-origin' });
    const answer = await response.json();
    if (!response.ok) throw Object.assign(new Error(answer.code), { code: answer.code });
    return answer;
  }

  if (page === 'method-done') {
    // The issuer may nest its frames, so the message goes to the top window; only our own page can read it.
    window.top.postMessage('obs-method-done', location.origin);
    return;
  }

  if (page === 'return') {
    // The issuer's page posted here. Going on from our own page lets the browser send its cookie again.
    const token = sessionStorage.getItem(KEY);
    if (token) location.replace('/pay/' + token + '#returned');
    else say('Поверніться на вкладку з оплатою та оновіть її.');
    return;
  }

  const token = location.pathname.split('/')[2];
  const base = '/pay/' + token;

  if (page === 'method') {
    call(base + '/state').then(state => {
      if (state.step !== 'METHOD') { location.replace(base); return; }
      let finished = false;
      const finish = completed => {
        if (finished) return;
        finished = true;
        call(base + '/authenticate', { browser: browser(), methodCompleted: completed })
          .then(next => location.replace(next.step === 'CHALLENGE' ? base + '/challenge' : base))
          .catch(error => { if (error.code === 'ANOTHER_BROWSER') call(base + '/abandon', {}).finally(() => location.replace(base)); else location.replace(base); });
      };
      window.addEventListener('message', event => { if (event.origin === location.origin && event.data === 'obs-method-done') finish(true); });
      const frame = document.createElement('iframe');
      frame.name = 'issuer'; frame.hidden = true;
      // Without permission to move this window or open others.
      frame.setAttribute('sandbox', 'allow-scripts allow-same-origin allow-forms');
      document.body.append(frame);
      post(state.methodUrl, 'threeDSMethodData', state.methodData, 'issuer');
      setTimeout(() => finish(false), 10000);
    }).catch(() => { say('Немає зв\'язку. Оновлюємо стан оплати…'); setTimeout(() => location.replace(base), 2000); });
    return;
  }

  if (page === 'challenge') {
    call(base + '/state').then(state => {
      if (state.step !== 'CHALLENGE') { location.replace(base); return; }
      sessionStorage.setItem(KEY, token);
      post(state.acsUrl, 'creq', state.creq, '_self');
    }).catch(() => say('Немає зв\'язку. Оновіть сторінку.'));
    return;
  }

  const returned = location.hash === '#returned';
  let timer;
  function render(state) {
    clearTimeout(timer);
    show('order', true);
    $('merchant').textContent = state.merchant;
    $('amount').textContent = new Intl.NumberFormat('uk-UA', { style: 'currency', currency: state.currency }).format(state.amount);
    $('description').textContent = state.description;
    $('back').href = state.returnUrl;
    show('card', state.step === 'OPEN');
    show('ways', state.step === 'OPEN');
    if (state.cards) offer(state);
    show('challenge', state.step === 'CHALLENGE');
    show('back', state.step === 'PAID' || state.step === 'CLOSED');
    switch (state.step) {
      case 'OPEN':
        say(state.declineCode ? (DECLINES[state.declineCode] || 'Банк відхилив оплату.') + ' Спробуйте ще раз або візьміть іншу картку.' : '');
        break;
      case 'METHOD':
        say('Перевіряємо картку…');
        location.replace(base + '/method');
        break;
      case 'CHALLENGE':
        say('Банк, який випустив картку ' + state.maskedNumber + ', просить підтвердити оплату.');
        break;
      case 'PROCESSING':
        say('Банк обробляє оплату. Не платіть повторно.');
        timer = setTimeout(refresh, 2000);
        break;
      case 'PAID':
        say('Оплачено.');
        timer = setTimeout(() => location.assign(state.returnUrl), 3000);
        break;
      default:
        say('Ця оплата вже закрита. Поверніться до магазину.');
    }
  }
  // Kept cards, wallets and the permission to keep a new card. Only the full state carries them.
  function offer(state) {
    show('consent', state.customer);
    $('terms').textContent = state.recurring
      ? 'Дозволяю магазину «' + state.merchant + '» зберегти картку й надалі списувати кошти без моєї участі. Дозвіл можна скасувати в магазині.'
      : 'Зберегти картку для наступних оплат у магазині «' + state.merchant + '».';
    show('wallets', Boolean(state.wallets));
    $('wallets').href = base + '/wallet';
    $('saved').replaceChildren(...state.cards.map(card => {
      const button = document.createElement('button');
      button.type = 'button'; button.className = 'plain';
      button.textContent = 'Оплатити карткою •••• ' + card.maskedNumber.slice(-4) + ', діє до ' + card.expiry;
      button.addEventListener('click', () => pay('/saved', { cardId: card.id, consent: $('save').checked, browser: browser() }));
      return button;
    }));
  }
  function pay(path, body) {
    clearTimeout(timer);
    for (const button of document.querySelectorAll('button')) button.disabled = true;
    say('Перевіряємо картку…');
    call(base + path, body).then(state => {
      $('card').reset();
      if (state.step === 'CHALLENGE') location.assign(base + '/challenge');
      // After a refusal the page needs the kept cards again.
      else if (state.step === 'OPEN') refresh();
      else render(state);
    }).catch(failed).finally(() => { for (const button of document.querySelectorAll('button')) button.disabled = false; });
  }
  function failed(error) {
    const [text, field] = ERRORS[error.code] || ['Не вдалося зв\'язатися з банком. Оновлюємо стан оплати…'];
    say(text);
    if (field) { $(field).setAttribute('aria-invalid', 'true'); $(field).focus(); }
    // The payment may have gone through although the answer was lost.
    else if (error.code !== 'PAYMENT_NOT_FOUND' && error.code !== 'ANOTHER_BROWSER') timer = setTimeout(refresh, 2000);
  }
  function refresh() { return call(base + '/state').then(render).catch(failed); }
  function abandon() { return call(base + '/abandon', {}).then(refresh).catch(failed); }

  $('number').addEventListener('input', event => {
    event.target.value = event.target.value.replace(/\D/g, '').slice(0, 19).replace(/(.{4})(?=.)/g, '$1 ');
  });
  $('expiry').addEventListener('input', event => {
    const digits = event.target.value.replace(/\D/g, '').slice(0, 4);
    event.target.value = digits.length > 2 ? digits.slice(0, 2) + '/' + digits.slice(2) : digits;
  });
  $('card').addEventListener('input', event => event.target.removeAttribute('aria-invalid'));
  $('card').addEventListener('submit', event => {
    event.preventDefault();
    pay('/card', { number: $('number').value.replace(/ /g, ''), expiry: $('expiry').value, cvv: $('cvv').value, save: $('save').checked, browser: browser() });
  });
  // The buyer may have confirmed already, for example in the bank's app.
  $('confirm').addEventListener('click', () => call(base + '/complete', {}).then(state => {
    if (state.step === 'CHALLENGE') location.assign(base + '/challenge'); else if (state.step === 'OPEN') refresh(); else render(state);
  }).catch(failed));
  window.addEventListener('pageshow', event => { if (event.persisted) refresh(); });
  $('another').addEventListener('click', abandon);

  if (returned) {
    history.replaceState(null, '', base);
    sessionStorage.removeItem(KEY);
    say('Перевіряємо підтвердження…');
    call(base + '/complete', {}).then(state => state.step === 'OPEN' ? refresh() : render(state)).catch(error => {
      if (error.code === 'ANOTHER_BROWSER') abandon().then(() => say(ERRORS.ANOTHER_BROWSER[0])); else failed(error);
    });
  } else refresh();
})();
