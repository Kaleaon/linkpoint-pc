# Mirror cycle 77 — Windows follow-up: confirmed L$ payment modal

Mirror of Linkpoint-Android remote main `a5a82c21` (Merge PR #3, 2026-12-02):
confirmed L$ payment modal, PayPriceReply support, and tappable balance
notices. The bridge half landed in this cycle (`LindenPayment.kt`,
entry points in `Main.kt` / `Search.kt`, `--selftest` vectors); this
file is the WinUI 3 native-shell translation, spec-only — no MSVC/WinUI
compile exists in this sandbox. UNVERIFIED-ON-WINDOWS until Joe runs it.

## What the bridge landed (for the WinUI translator)

- `LindenPayment.kt` — `PcPaymentTarget` (Resident / InWorldObject),
  `PcObjectPayPrice` (PAY_HIDE = -1, PAY_DEFAULT = -2, MAX 4 buttons,
  DEFAULT_BUTTONS [1, 5, 10, 20]), `PcPaymentValidator`
  (TRANS_GIFT 5001 / TRANS_PAY_OBJECT 5008, 254-byte description cap),
  `PcPaymentValidationResult`, `PcPaymentNotice` / `PcPaymentStatus` /
  `PcPaymentDirection`, `PcPaymentSubmissionResult`, `PcLindenPayment`
  (the modal defaults: preset mapping, digits-only custom input max 9,
  ENTRY → CONFIRM gate), `PcPaymentNoticeLog` (newest-first, max 100),
  `submitPcPayment` (re-validates, then sends via the base's
  `payResident` / `payObject`, Low 311), `LindenPaymentDialog` (Swing
  JDialog, ENTRY → CONFIRM), `BalanceAndPaymentsDialog` (balance +
  refresh + sent notices + U-21 transaction history).
- Entry points in the bridge: "Pay L$…" on the Friends tab (selected
  friend), the Nearby tab (selected avatar), the Profile tab (loaded
  profile), the Area Search tab (selected object — enabled only when
  the hit has a full UUID), and the header "L$ Payments" button (the
  tappable balance pill). Sent notices are tappable: double-click
  re-opens the payment modal for that target.
- Selftest vectors (`runMirrorCycle77PaymentChecks`, `--selftest`):
  vendor `[75, HIDE, 150, DEFAULT]` → `[75, 150, 20]`; tip jar
  `(25, [25, 50, 100, 250])` → presets + custom prefilled "25";
  default prim (all DEFAULT) → `[1, 5, 10, 20]`; locked object (all
  HIDE) → not payable; resident `[1, 5, 10, 20]` + custom; before
  PayPriceReply, object presets + custom stay hidden; empty draft
  cannot advance or transmit; valid preset advances ENTRY → CONFIRM
  but never transmits from ENTRY; zero invalid; 501 over a 500 balance
  is InsufficientBalance(500, 501); rule order self-transfer →
  payability → amount → balance-null → over-balance → Valid;
  description truncates to 252 bytes on a code-point boundary.
- Base surface used (read-only, local base-seed 9ab9dd4): `payResident`
  / `payObject` / `transferMoney` (Low 311), `refreshBalance` (Low 313),
  `balance` flow, MoneyBalanceReply TransactionInfo → `moneyTransactions`
  + U-21 `transactionHistory`, `requestObjectProperties` (Medium 5 →
  Medium 10). Base follow-up owed (U-20 remainder): PayPriceReply
  decode (Low 162), `requestPayPrice` builder (Low 161),
  `ObjectPayPrice` / `PaymentValidator` / `PaymentNotice` /
  `paymentNotices` / `submitConfirmedPayment` /
  `requestObjectPayPrice`. Until that lands, the bridge object path
  shows loading → pay-price-unavailable (presets + custom hidden, the
  trunk rule for "no reply yet"); the mapping is implemented and
  pinned, and the dialog takes an injected `PcObjectPayPrice` as the
  wiring point.
- Trunk numbers bug (do NOT mirror): PR #3 decodes
  ObjectPropertiesFamily on Medium **9** — the generated
  `message_template.msg` stubs say Medium **10** (Medium 9 is
  ObjectProperties), and the base already decodes Medium 10. The
  bridge uses the base's Medium 10 decode. Flagged to the mirror
  parent as a trunk-side fix, same class as the 430/431 script-dialog
  bug.

## WinUI 3 translation

### 1. The modal: a ContentDialog with two explicit steps

- `LindenPaymentDialog` — a WinUI 3 `ContentDialog` (not a flyout:
  money moves here) with two pages, ENTRY then CONFIRM, driven by the
  same `PcLindenPayment` rules ported to C# (or to the C++/WinRT
  view-model — whichever the shell's dialog layer uses; the bridge's
  Kotlin rules are the spec, port them 1:1, do not re-derive them):
  - ENTRY: recipient / object name, owner name (objects only), live
    balance with a Refresh button (`MoneyBalanceRequest`, Low 313),
    preset buttons as a radio group, digits-only custom amount
    (`NumberBox` with integer-only input, max 9 digits), optional
    note (residents only), validation line, Cancel + "Review L$ N".
    "Review" is enabled ONLY on a Valid draft.
  - CONFIRM: "Please confirm the exact payment details" + recipient,
    owner, exact amount, balance-after, note; Back + "Confirm Pay
    L$ N". ONLY this button calls the submit path. Back returns to
    ENTRY with the draft intact. Dismissing (X / Esc / click-outside
    if enabled) sends nothing.
  - The dialog NEVER sends from ENTRY: the view-model exposes
    `CanAdvanceToConfirmation` (ENTRY + Valid) and
    `CanTransmitMoneyTransfer` (CONFIRM + Valid) as separate gates,
    and the submit function re-validates before sending — a stale
    caller cannot slip a single-tap send through.
- Resident presets are always `[1, 5, 10, 20]` + custom. Object
  presets come from the `PcObjectPayPrice` the shell holds: while it
  is null the dialog shows the loading state (progress ring +
  "Loading this object's pay price…") with presets + custom hidden;
  if the fetch fails it shows the unavailable panel with Close only.
  PAY_HIDE hides that button, PAY_DEFAULT resolves to the resident
  default at the same index, `defaultPayPrice > 0` pre-fills custom,
  all-HIDE means "This object has disabled all L$ payment options."
- Validation messages (resw keys below): empty amount shows no
  message (the Review button is simply disabled); invalid amount,
  balance-unavailable, insufficient balance (names both figures),
  self-transfer, custom-hidden, object-not-payable.
- Balance-after on CONFIRM is `balance - amount` when the balance is
  known, "L$ —" otherwise. The balance is the cached
  `session.balance`; the grid is the authority — a refusal arrives as
  a MoneyBalanceReply with success = false and the unchanged balance.

### 2. Entry points (mirror the bridge's five)

- Friends tab: "Pay L$…" beside "Offer teleport", enabled only with
  a friend selected; opens the modal for that resident.
- Nearby/Radar tab: same, for the selected nearby avatar.
- Profile (3030): "Pay L$…" beside "Load profile", enabled only
  once a profile is loaded.
- Area Search: "Pay L$…" in the per-hit action row, enabled only
  when the selected hit has a full UUID; opens the modal for the
  object (localId + ownerId from the hit's properties).
- Header: the L$ balance pill is a real Button (not a TextBlock) —
  tapping it opens the Balance & Payments dialog. The existing
  "Refresh L$" header button stays as the balance refresh.
- There is NO object context-menu entry yet: the bridge has no
  per-face picker (right-click is pan), so the object entry point is
  Area Search until picking lands. Do not invent a 3D-view context
  menu for this.

### 3. Balance & Payments dialog

- A `ContentDialog` (or a Flyout anchored to the header pill — the
  shell's call; the bridge uses a dialog) with: current balance +
  Refresh; "Payments sent this session" list (newest first, max 100,
  each row tappable → re-opens the payment modal for that target);
  "Transaction history" list from the session's U-21 ledger (settled
  and refused MoneyBalanceReply transactions as the grid reported
  them, with counterpart names). A sent notice stays SENT until a
  MoneyBalanceReply confirms or refuses it — the dialog never marks
  a payment confirmed on send alone.

### 4. C-ABI amendments (for the native shell, when the C-ABI lands)

The bridge calls the base session directly; the native shell goes
through the C ABI, so the pay-price half needs new surface (the send
half already exists in the C-ABI spec's session calls — verify at
implementation time; if `lp_pay_resident` / `lp_pay_object` do not
exist yet, add them as contract-only until the base claim lands
them):

- Event `LP_EVENT_PAY_PRICE` (next free kind — check the header
  draft's highest kind first): fires with the object id when a
  PayPriceReply arrives.
- Getter `lp_pay_price_json(object_id)`: the last PayPriceReply for
  that object as `{ "object_id", "default_pay_price", "buttons": [] }`,
  or null when none arrived. The shell maps it through the
  `PcObjectPayPrice` rules — the C ABI carries the wire values, the
  shell applies PAY_HIDE / PAY_DEFAULT.
- Action `lp_request_pay_price(object_id)`: sends RequestPayPrice
  (Low 161) + RequestObjectPropertiesFamily (Medium 5) and waits up
  to 4 s for the reply (the trunk's timeout), returning the pay
  price or null. Contract-only until the base lands the decode.
- Event `LP_EVENT_PAYMENT_NOTICE`: fires on MoneyBalanceReply
  transaction notices (the base's `moneyTransactions` flow), so the
  shell's sent list can move SENT → CONFIRMED / FAILED without
  polling. The existing `lp_transactions_json` (U-21) covers the
  ledger half.
- No new credential surface: payments send over the existing
  session; the amount + destination are explicit at every call site,
  there are no defaults that could pay the wrong party, and the core
  never retries a payment.

### 5. Strings (en/Resources.resw — add; fr/ja follow in the U-63 i18n pass)

- `PaymentDialogTitle` "Pay L$" / `PaymentDialogConfirmTitle`
  "Confirm L$ Payment" / `PaymentDialogResidentSubtitle`
  "Resident Transfer" / `PaymentDialogObjectSubtitle`
  "In-World Object Payment"
- `PaymentRecipient` "Recipient" / `PaymentObject` "Object" /
  `PaymentOwner` "Owner" / `PaymentBalance` "Your Balance" /
  `PaymentBalanceAfter` "Balance After"
- `PaymentQuickAmounts` "Quick Amounts" / `PaymentVendorAmounts`
  "Vendor Amounts" / `PaymentCustomAmount` "Custom L$ Amount" /
  `PaymentNote` "Payment note (optional)"
- `PaymentReview` "Review Payment" / `PaymentReviewAmount`
  "Review L$ {0}" / `PaymentConfirm` "Confirm Pay L$ {0}" /
  `PaymentBack` "Back" / `PaymentCancel` "Cancel"
- `PaymentLoadingPayPrice` "Loading this object's pay price…" /
  `PaymentPayPriceUnavailable` "This object's pay price is
  unavailable." / `PaymentNotPayable` "This object has hidden all
  L$ payment buttons and custom input."
- `PaymentInvalidAmount` "Enter a whole-number amount of at least
  L$ 1." / `PaymentBalanceUnavailable` "Waiting for your L$ balance
  from the grid. Tap Refresh to retry." /
  `PaymentInsufficientBalance` "Insufficient balance: L$ {0}
  exceeds your available L$ {1}." / `PaymentSelfTransfer` "You
  cannot send L$ to yourself." / `PaymentCustomHidden` "This vendor
  only accepts its preset L$ buttons." / `PaymentObjectNotPayable`
  "This object has disabled all L$ payment options."
- `PaymentConfirmHeading` "Please confirm exact payment details" /
  `PaymentExactAmount` "Exact Amount" / `PaymentDisconnected`
  "Disconnected from simulator. Payment was not sent."
- `BalanceDialogTitle` "L$ Balance & Payments" /
  `BalanceDialogSubtitle` "Live Region Balance & Session Transfers" /
  `BalanceCurrent` "Current Balance" / `BalanceRefresh` "Refresh" /
  `BalanceSentTitle` "Session Payment Notices ({0})" /
  `BalanceSentEmpty` "No payments sent yet this session." /
  `BalanceHistoryEmpty` "No settled transactions yet this session."
- `PaymentActionLabel` "Pay L$…" / `PaymentsButtonLabel`
  "L$ Payments"

### 6. Gaps / open items

- G1 — Object pay prices cannot arrive until the base lands the
  PayPriceReply decode + `requestPayPrice` (U-20 base follow-up).
  The bridge shows the unavailable panel; the WinUI shell must do
  the same — never fall back to a guessed default or a free-form
  amount for a vendor.
- G2 — The trunk's Medium-9 ObjectPropertiesFamily decode is wrong
  (correct: Medium 10). The WinUI shell must use Medium 10; if any
  shared code was copied from the trunk's PR #3 decode, fix the
  number before it ships.
- G3 — No live transfer leg anywhere: real-L$ sending is Joe-gated.
  The WinUI dialog's Confirm path is verified with vectors + the
  bridge harness only until Joe runs it.
- G4 — The 3D-view object context menu does not exist in either
  shell (no per-face picker); the object pay entry point stays Area
  Search.
- G5 — `submitConfirmedPayment` is the trunk's ONLY sender of
  MoneyTransferRequest; the old unguarded `payObject` is re-gated
  through it there. In the base, `payObject` is still the old direct
  version — the bridge re-validates in `submitPcPayment` instead.
  When the base lands `submitConfirmedPayment`, the bridge should
  switch to it and delete the local re-validation (recorded here so
  the switch is not forgotten).
- G6 — fr/ja strings for §5 are owed in the U-63 i18n pass; en only
  in this cycle.
