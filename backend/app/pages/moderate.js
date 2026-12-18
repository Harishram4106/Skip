// Everything shown here was written by the people being reported, so it only ever goes
// in as text, never as markup.
const token = location.hash.slice(1);
const at = (id) => document.getElementById(id);
const status = document.querySelector('[role=status]');

async function send(path, body) {
  const response = await fetch(path, {
    method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ token, ...body }),
  });
  const answer = await response.json();
  if (!response.ok) throw new Error(typeof answer.detail === 'string' ? answer.detail : 'This link is not valid');
  return answer;
}

function say(text, kind) {
  status.textContent = text;
  status.className = kind;
}

async function load() {
  const item = await send('/moderation', {});
  at('where').textContent = `A ${item.kind} of ${item.placeName} by ${item.userName}`;
  at('rating').textContent = item.rating ? '★'.repeat(item.rating) : '';
  at('text').textContent = item.text;
  if (item.photoUrl) { at('photo').src = item.photoUrl; at('photo').hidden = false; }
  for (const reason of item.reasons) {
    const row = document.createElement('li');
    row.textContent = reason;
    at('reasons').append(row);
  }
  at('state').textContent = { hidden: 'Hidden for now.', kept: 'You decided to keep this.' }[item.status] ?? 'Still visible in the app.';
  at('item').hidden = false;
  say('', '');
}

document.querySelectorAll('[data-action]').forEach((button) => button.addEventListener('click', async () => {
  if (button.dataset.action === 'suspend' && !confirm('This removes every review and photo they posted. Continue?')) return;
  try {
    const { message } = await send('/moderation/decide', { action: button.dataset.action });
    at('item').hidden = true;
    say(message, 'ok');
  } catch (error) { say(error.message, 'bad'); }
}));

load().catch((error) => say(error.message, 'bad'));
