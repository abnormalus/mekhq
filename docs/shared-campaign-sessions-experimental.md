# Shared campaign sessions: experimental first milestone

This branch implements the first host-controlled campaign session; it does **not** yet connect the guest's native MekHQ UI or automatically join a MegaMek mission. The target is the existing native MekHQ UI, with roughly the same browsing experience as the host and mutation actions disabled or hidden according to individually configurable permissions. The browser client is a temporary, deliberately small vertical slice to validate connection, authentication, guest approval, live campaign read models, and proposal processing before undertaking the native UI integration.

## Trying the session locally

The host needs an HTTPS certificate and its private key in a PKCS#12 keystore. For development on the same computer, create a test certificate with the suite's Java keytool:

```sh
keytool -genkeypair -alias mekhq-coop -keyalg RSA -keysize 3072 -storetype PKCS12 \
  -keystore mekhq-coop-local.p12 -dname "CN=localhost" \
  -ext "SAN=dns:localhost,ip:127.0.0.1" -validity 30
```

Use a unique, strong keystore password, and do not share the private key or commit the keystore. A guest must trust the host certificate through a secure, independently verified process, and the URL must use a name/IP in its subject alternative names. A self-signed test certificate is not appropriate for general internet deployment. Do not tell guests to bypass certificate warnings.

1. In the experimental fork, open a campaign and select **Manage Campaign > Share Campaign (Experimental)**.
2. Use the default loopback address for same-machine testing, port 8443 (or another unused port), the keystore path/password, and a separate join password of at least 12 characters.
3. Open the invite URL in a browser with an appropriately trusted certificate. For remote testing use an explicit host interface and a certificate valid for its name/IP on a trusted LAN or private VPN. Start with loopback; do not forward a public port. No automatic port forwarding or server discovery is implemented.
4. Enter a guest display name and join password. The host must choose **View + propose** or **Read only** in the host dialog. A password is not sufficient to view campaign data.
5. Refresh the guest page to browse the current roster and unit market. A guest with proposal permission can suggest an offer; only the local host can process or reject it.
6. Confirm the unit and price before approving a proposal. The normal market rules will determine whether it is affordable, and whether it is delivered or swindled. Approved means the existing market flow consumed the offer; it is not a delivery guarantee.
7. End the session by closing the host dialog. It also closes when the campaign menu is detached or its owner window is disposed. Revoking a guest immediately invalidates the session token and rejects that guest's pending suggestions. Refresh is manual; idle sessions expire after 30 minutes. Session history is intentionally ephemeral and is not saved in the campaign.

## Implementation boundaries

- `CampaignSession`: pure session/permission/proposal state machine. All calls are serialized by the host on the Swing event dispatch thread. Offer identities are session-scoped; date and quoted offer are rechecked before purchase. This is not a persistent or distributed Campaign object.
- `MekHQCampaignAccess`: only adapter accessing the live Campaign. Its approval operation revalidates the quote and calls the current `AbstractUnitMarket.purchaseOffers` rather than implementing separate pricing, finances, delivery or swindle logic.
- `CampaignSessionServer`: HTTPS transport with a salted PBKDF2 join verifier, bounded form submissions, rate-limited enrollment, opaque Secure/HttpOnly/SameSite cookies, per-session CSRF tokens, scope checks, escaped HTML, and no remote host administration route. No arbitrary file access or deserialization. It uses a small bounded worker pool; only the host event thread accesses campaign state.
- `SharedCampaignDialog`: local administrator UI and session lifetime. No guest-side command can approve or debit a purchase.

## Next phases

The native guest should look like MekHQ, with permission-controlled capabilities, not a redesigned campaign manager. Refactor reusable panels in place so the host keeps its existing controller, while a guest uses typed remote read models and actions backed by the same application services. UI disabling is for usability; the host must still check permissions on every remote request. Expose TO&E and maintenance browsing first, then controlled edits; use the existing MegaMekLab editor locally, with the host validating any submitted unit file and refit. Avoid extending the browser UI into a second full campaign system.

Mission handoff is the next integration: publish approved guest invitations from `MekHQ.startHost` after the native MegaMek game is ready, join using the existing MegaMek Client and player/team mechanism, and keep the normal lobby's entity ownership assignment. The host retains campaign import authority. Verify both normal and StratCon launches, native client connection readiness, result mapping and disconnect fallback. Do not create artificial bot player slots or duplicate the MegaMek battle protocol.

## Verification

- Unit tests cover enrollment, host grants, revocation, CSRF, stale prices, duplicate approvals, concurrent guest interest in the same offer, and a single authoritative purchase.
- A standalone core smoke run passed 18 assertions.
- New sources compile against the available suite APIs with compatibility-only adjustments to two unrelated newer upstream calls (legacy transport refund and recorded purchase amount); those adjustments are not committed and no modified live installation or deployable test jar was produced.
- A real TLS loopback smoke was attempted with a generated test keystore; the execution sandbox blocked socket binding. Before distributing this feature, run the actual HTTPS flow on an unrestricted development machine, exercise host UI and purchase approval against a disposable campaign, and verify failure/closure behavior. Full Gradle/JUnit and end-to-end application tests remain outstanding.
- This is experimental and has not received a security review. Keep it off public networks; do not advertise it as production-ready.

