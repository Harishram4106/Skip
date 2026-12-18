// Sends a form as JSON and shows the server's answer in its status line.
function handle(id, path, read) {
  const form = document.getElementById(id);
  if (!form) return;
  const button = form.querySelector('button');
  const status = form.querySelector('[role=status]');
  const say = (text, kind) => { status.textContent = text; status.className = kind; };

  form.addEventListener('submit', async (event) => {
    event.preventDefault();
    const body = read();
    if (typeof body === 'string') return say(body, 'bad');
    button.disabled = true;
    say('One moment…', '');
    try {
      const response = await fetch(path, {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
      });
      const answer = await response.json();
      if (response.ok) {
        form.querySelectorAll('input, label, button, p:not([role])').forEach((element) => element.remove());
        return say(answer.message, 'ok');
      }
      say(typeof answer.detail === 'string' ? answer.detail : 'Please check what you entered', 'bad');
    } catch {
      say("Couldn't reach Skip. Check your connection and try again.", 'bad');
    }
    button.disabled = false;
  });
}

const value = (id) => document.getElementById(id).value;

handle('reset', '/reset-password', () => {
  const token = location.hash.slice(1);
  if (!token) return 'Open this page from the link in your email';
  if (value('password') !== value('again')) return "The two passwords don't match";
  return { token, newPassword: value('password') };
});
// A button rather than automatic: some mail scanners open every link they see.
handle('verify', '/verify-email', () => {
  const token = location.hash.slice(1);
  return token ? { token } : 'Open this page from the link in your email';
});
handle('delete', '/delete-account', () => ({ email: value('email'), password: value('password') }));
