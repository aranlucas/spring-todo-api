# Sign in

People sign in with the shared Sidequest account. The app sits behind a proxy, so it must build its callback address from the forwarded headers.

## Sub-features

- The redirect to the provider, with PKCE.
- A safe session cookie.
- A forged callback is refused.

## How to get to it (user POV)

Open `/oauth2/authorization/sidequest` on the public address.

## Driving it with curl

Preconditions: the helpers from [README.md](README.md).

1. Start a login behind a proxy. Expect a `Location` with `redirect_uri=https://todo.example.com/login/oauth2/code/sidequest`, `code_challenge_method=S256`, a `state` and a `nonce`, and a cookie with `Secure; HttpOnly; SameSite=Lax`.

   ```sh
   web -D - -o /dev/null -H 'X-Forwarded-Proto: https' -H 'X-Forwarded-Host: todo.example.com' "$URL/oauth2/authorization/sidequest" | grep -iE '^(location|set-cookie)'
   ```

2. Send a forged callback. Expect a redirect to `/login?error`.

   ```sh
   web -o /dev/null -w '%{redirect_url}\n' "$URL/login/oauth2/code/sidequest?code=x&state=forged"
   ```

## Gotchas

- Do not follow the redirect. It leads to the real provider.
- The jar's HTTPS proxy setting points at a closed port, so the app itself cannot reach the provider.
- Not verified: a full sign-in. It needs the real shared account.
