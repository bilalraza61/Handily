'use strict';

const $ = (id) => document.getElementById(id);
const UNITS = ['B', 'KB', 'MB', 'GB', 'TB'];

let token = remembered();
let isShown = false;
let isOver = false;
let misses = 0;
let freeBytes = 0;
let phone = 'the phone';
const waiting = [];
let isSending = false;

/** Survives loading the page again. A browser may forbid it, and then people have to connect again. */
function remembered() {
  try {
    return sessionStorage.getItem('token');
  } catch {
    return null;
  }
}

function remember(value) {
  token = value;
  try {
    if (value) sessionStorage.setItem('token', value);
    else sessionStorage.removeItem('token');
  } catch {}
}

function formatBytes(bytes) {
  let value = bytes;
  let unit = 0;
  while (Math.round(value) >= 1000 && unit < UNITS.length - 1) {
    value /= 1000;
    unit++;
  }
  const digits = unit === 0 || value >= 100 ? 0 : value >= 10 ? 1 : 2;
  return `${Number(value.toFixed(digits))}\u00a0${UNITS[unit]}`;
}

function show(title, text, { number = null, form = false } = {}) {
  $('share').hidden = true;
  $('message').hidden = false;
  $('message-title').textContent = title;
  $('message-text').textContent = text;
  $('number').hidden = number === null;
  $('number').textContent = number ?? '';
  $('code-form').hidden = !form;
}

function askForCode() {
  show('Type the code', 'It is on the phone, below the address of this page.', { form: true });
  $('code').focus();
}

function end(title, text) {
  isOver = true;
  remember(null);
  show(title, text);
}

async function join(secret) {
  const response = await fetch('/api/join', {
    method: 'POST',
    body: JSON.stringify({ ...secret, touch: navigator.maxTouchPoints > 1 }),
  });
  if (response.ok) {
    remember((await response.json()).token);
    check();
    return null;
  }
  const { isOver: isTooLate } = await response.json().catch(() => ({}));
  if (isTooLate) end('This link has expired', 'Make a new one on the phone, then open that.');
  return 'That code is not right. Check it on the phone.';
}

async function check() {
  if (isOver || !token) return;
  try {
    const response = await fetch('/api/state', { headers: { 'X-Handily-Token': token } });
    if (response.status === 403) {
      remember(null);
      return askForCode();
    }
    const state = await response.json();
    misses = 0;
    phone = state.device;
    if (state.state === 'refused') return end('Not connected', `Someone tapped Don’t allow or Disconnect on ${phone}.`);
    if (state.state === 'asking') {
      show(`Tap Allow on ${phone}`, 'It shows the same number:', { number: state.number });
    } else {
      freeBytes = state.freeBytes;
      if (!isShown) showFiles(state);
    }
  } catch {
    // A phone that is busy may miss one.
    if (++misses >= 3 && !isSending) {
      return end(`${phone[0].toUpperCase()}${phone.slice(1)} is no longer connected`, 'Check that both devices are on the same Wi-Fi. Then open the link that the phone shows now.');
    }
  }
  setTimeout(check, isShown ? 4000 : 1000);
}

function row(name, detail) {
  const item = document.createElement('li');
  const text = document.createElement('div');
  const title = document.createElement('span');
  const info = document.createElement('span');
  title.className = 'name';
  title.textContent = name;
  info.className = 'detail';
  info.textContent = detail;
  text.append(title, info);
  item.append(text);
  return { item, text, info };
}

function showFiles({ files, hasArchive, freeBytes: free }) {
  isShown = true;
  $('message').hidden = true;
  $('share').hidden = false;
  document.title = `Handily: ${phone}`;

  $('download-title').textContent = files.length > 0 ? `Files from ${phone}` : `Connected to ${phone}`;
  files.forEach(({ name, size }, index) => {
    const { item } = row(name, size === null ? '' : formatBytes(size));
    const link = document.createElement('a');
    link.href = `/files/${token}/${index}`;
    link.download = '';
    link.textContent = 'Download';
    link.setAttribute('aria-label', `Download ${name}`);
    item.append(link);
    $('files').append(item);
  });
  $('all').hidden = !hasArchive;
  $('all').href = `/files/${token}/all`;
  $('where').hidden = files.length === 0;
  $('where').textContent = /iPhone|iPad/.test(navigator.userAgent) || (/Mac/.test(navigator.userAgent) && navigator.maxTouchPoints > 1)
    ? 'Your files go to the Downloads folder in the Files app.'
    : 'Your files go to the Downloads folder.';

  $('upload').hidden = free === null;
  $('upload-title').textContent = `Send files to ${phone}`;
}

function add(files) {
  for (const file of files) {
    const { item, text, info } = row(file.name, 'Waiting');
    const bar = document.createElement('progress');
    bar.max = 1;
    bar.value = 0;
    bar.setAttribute('aria-label', file.name);
    text.append(bar);
    $('uploads').append(item);
    waiting.push({ file, info, bar });
  }
  sendNext();
}

async function sendNext() {
  if (isSending) return;
  const next = waiting.shift();
  if (!next) return;
  isSending = true;
  const { file, info, bar } = next;
  const problem = file.size > freeBytes ? `Too big. ${phone} has ${formatBytes(freeBytes)} left.` : await send(file, info, bar);
  isSending = false;
  bar.remove();
  info.textContent = problem ?? `Sent, ${formatBytes(file.size)}`;
  info.classList.toggle('failed', problem !== null);
  if (problem === null) freeBytes -= file.size;
  sendNext();
}

/** Resolves with what went wrong, or null. `fetch` cannot tell how far it is. */
function send(file, info, bar) {
  return new Promise((resolve) => {
    const request = new XMLHttpRequest();
    request.open('POST', `/api/upload?name=${encodeURIComponent(file.name)}`);
    request.setRequestHeader('X-Handily-Token', token);
    request.setRequestHeader('Content-Type', 'application/octet-stream');
    request.upload.onprogress = ({ loaded }) => {
      bar.value = file.size ? loaded / file.size : 1;
      info.textContent = `${formatBytes(loaded)} of ${formatBytes(file.size)}`;
    };
    request.onload = () => {
      if (request.status === 200) resolve(null);
      else if (request.status === 507) resolve(`${phone} could not save this file. It may be out of space.`);
      else resolve('Not sent. Connect to the phone again.');
    };
    request.onerror = () => resolve('Not sent. The connection was lost, so choose this file again.');
    request.send(file);
  });
}

$('code-form').addEventListener('submit', async (event) => {
  event.preventDefault();
  $('code-error').textContent = '';
  try {
    $('code-error').textContent = (await join({ code: $('code').value })) ?? '';
  } catch {
    $('code-error').textContent = 'Can’t reach the phone. Check that both devices are on the same Wi-Fi.';
  }
});

$('pick').addEventListener('click', () => $('picker').click());
$('picker').addEventListener('change', () => {
  add([...$('picker').files]);
  $('picker').value = '';
});

for (const type of ['dragover', 'dragleave', 'drop']) {
  document.addEventListener(type, (event) => {
    event.preventDefault();
    $('upload').classList.toggle('over', type === 'dragover');
    if (type === 'drop' && isShown && !$('upload').hidden) add([...event.dataTransfer.files]);
  });
}

window.addEventListener('beforeunload', (event) => {
  if (isSending) event.preventDefault();
});

const key = location.hash.slice(1);
history.replaceState(null, '', '/');
if (key) {
  join({ key })
    .then((problem) => problem && !isOver && end('This link no longer works', 'Scan the code that the phone shows now.'))
    .catch(() => end('Can’t reach the phone', 'Check that both devices are on the same Wi-Fi, then scan the code again.'));
} else if (token) check();
else askForCode();
