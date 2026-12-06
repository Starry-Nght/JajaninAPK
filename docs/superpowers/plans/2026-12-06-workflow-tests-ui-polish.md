# Jajanin: Workflow Tests + Light UI Polish Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Pin the app's main buyer/seller workflows with automated tests and make a small, measured visual/copy cleanup, without changing any flow.

**Architecture:** Workflow tests are JVM JUnit tests that chain the existing pure decision functions (payment window, cancel/pay guards, seller status pipeline, PO guard, revenue) in the order a real order travels. An emulator smoke run covers launch and pre-login screens. UI polish edits only colors, sizes, offsets and string literals inside existing Canvas `draw*` functions and native overlays.

**Tech Stack:** Kotlin 2.0.21, JUnit 4.13.2 (`testImplementation` only), custom Canvas renderer `JajaninView`, Android emulator `Pixel_9_Pro`.

**Spec:** User request of 2026-12-06 (scope: 1. workflow testing, 2. light UI polish; no flow change).

## Global Constraints

- Do not change screen order, navigation, business logic, state transitions, DB schema, or Supabase API/RPC contracts.
- Do not add or remove features. Every button keeps the same hit key and action.
- No production data writes. Tests never call Supabase. The emulator run stops before login unless the user supplies a test account (browse only, no checkout).
- No new dependencies (no Robolectric, no Espresso).
- Copy: no em dash (`—`) in UI text (antislop R-02). Indonesian, plain, specific.
- Contrast: body text >= 4.5:1, large text >= 3:1 (R-25), checked with the WCAG formula.
- Design direction = the app's existing identity (current palette, Liquid Glass dock, Canvas cards). No new aesthetic. taste-skill's browser gate (`gate.mjs`) targets HTML pages and does not apply to this Canvas app; only its principles (hierarchy, equal edges, contrast, plain copy) are used.
- Final gate: `./gradlew testDebugUnitTest lintDebug assembleDebug` exits 0 with 0 failures.

## Review Focus

1. Paid order then cancel attempt: buyer cancel must be refused, revenue must keep the order.
2. Payment arriving after the 5-minute deadline: `buyerCanPayOrder` false, order not counted in revenue once cancelled.
3. Future pre-order: seller cannot advance past `confirmed` before pickup date (`sellerPoAdvanceBlockReason` non-null).
4. Cash order: never counted in revenue before `completed`.
5. Light-mode muted text after the color change still readable on `divider`-colored surfaces.

---

## Part A: Flows that will be tested

| # | Flow | How | Status today |
|---|---|---|---|
| A1 | Order lifecycle, Midtrans happy path: placed (pending, unpaid, 5-min deadline) -> pay allowed -> paid -> buyer cancel refused -> seller Konfirmasi -> Mulai siapkan -> Tandai siap diambil -> Selesaikan -> terminal; revenue counts it from the moment it is paid | New JVM workflow test | Pieces tested separately, never chained |
| A2 | Order lifecycle, expiry path: deadline passes -> pay refused, countdown 0 -> cancelled -> terminal, not in revenue | New JVM workflow test | Partly (`OrderCancellationAndUiPolicyTest`) |
| A3 | Pre-order path: future pickup date blocks advancing to preparing/ready; allowed on pickup day | New JVM workflow test | Partly (`OrderRepositoryTest.sellerOrderGuards...`) |
| A4 | Cash path: paid flag + completed required for revenue; seller can cancel unpaid pending | New JVM workflow test | Partly |
| A5 | Cart -> checkout summary: subtotal (price x qty per line) + `SERVICE_FEE` (1.000) = total shown | New JVM test (see Task 2) | Not tested |
| A6 | Catalog availability, cart keys, EXP, phone, chat payloads, OTA, scroll, revenue | Existing 75 tests, re-run | Covered |
| A7 | App launch + Splash -> Onboarding -> Welcome -> Login screen render, light and dark, no crash in logcat | Emulator smoke run (adb, screenshots) | Not automated |
| A8 | DB rules (`supabase/tests/*.sql`) | **Skipped**: needs Postgres; no psql/docker locally, and the only DB is production. Can run on a Supabase dev branch if you approve the branch cost | Not run |

### Task 1: Order lifecycle workflow tests (A1-A4)

**Files:**
- Create: `app/src/test/java/com/jajanin/app/workflow/OrderLifecycleWorkflowTest.kt`

**Interfaces (consumes, all existing):** `buyerCanPayOrder(AdminOrder, Long)`, `buyerCanCancelOrder(AdminOrder, Long)`, `sellerCanCancelOrder(AdminOrder)`, `sellerPoAdvanceBlockReason(AdminOrder, String)`, `statusNextAction(String)`, `isTerminalStatus(String)`, `remainingPaymentSeconds(String?, Long)`, `SellerRevenueCalculator.countsTowardsTodayRevenue(AdminOrder, String)`.

- [ ] Step 1: Write tests `midtransOrder_travelsFullPipeline_andCountsAsRevenueFromPayment`, `unpaidOrder_expiresAfterFiveMinutes_andNeverCountsAsRevenue`, `futurePreOrder_blocksSellerAdvanceUntilPickupDay`, `cashOrder_countsOnlyWhenCompletedAndPaid`. Each walks the order with `copy(status=..., paymentStatus=...)` and asserts every guard at every step.
- [ ] Step 2: Run `./gradlew testDebugUnitTest --tests "com.jajanin.app.workflow.*"`. These characterize existing behavior, so they are expected to pass.
- [ ] Step 3: Prove they can fail: temporarily change `statusNextAction` pending target to `STATUS_PREPARING` and `buyerCanCancelOrder` to ignore `paid`; run, expect FAIL in the named tests; revert; run, expect PASS.

### Task 2: Checkout summary pricing (A5)

**Files:**
- Modify: `app/src/main/java/com/jajanin/app/feature/buyer/cart/BuyerCartScreens.kt:395,407` (today: `val subtotal = lines.sumOf { (p, qty) -> p.priceIdr * qty }` and `subtotal + SERVICE_FEE`, inline in the draw code)
- Create: `app/src/main/java/com/jajanin/app/feature/buyer/cart/CartPricing.kt` with `internal fun checkoutSubtotal(lineTotals: List<Pair<Int, Int>>): Int` (unit price, qty) and `internal fun checkoutTotal(subtotal: Int): Int = subtotal + SERVICE_FEE`
- Test: `app/src/test/java/com/jajanin/app/feature/buyer/cart/CartPricingTest.kt`

- [ ] Step 1: Tests `checkoutTotal_addsServiceFeeOnce` (10_000 -> 11_000, 0 -> 1_000) and `checkoutSubtotal_multipliesPriceByQtyPerLine` ([(10_000,2),(5_000,1)] -> 25_000, empty -> 0). Run, expect FAIL (functions missing).
- [ ] Step 2: Create `CartPricing.kt`; in `BuyerCartScreens.kt` replace the two inline expressions with calls producing identical numbers. Run, expect PASS.

### Task 3: Emulator smoke run (A7)

- [ ] Boot `Pixel_9_Pro`, `adb install -r app/build/outputs/apk/debug/app-debug.apk`, launch, screenshot Splash/Onboarding/Welcome/Login in light and dark, `adb logcat -d | grep -E "FATAL|AndroidRuntime"` must be empty. Screenshots saved to the conversation artifacts folder as before/after evidence for Part B.

---

## Part B: UI parts to tidy (numbered, pick which ones)

Priority follows antislop tiers: HIGH = Hard Gate, MEDIUM = Purpose-Gate, LOW = Quality Lock.

| # | Pri | Where | Problem (evidence) | Fix (visual/copy only) |
|---|---|---|---|---|
| U1 | HIGH (R-25) | `core/ui/DrawKit.kt:32,60` light `muted` rgb(112,120,137) | 4.18:1 on `bg`, 4.43:1 on card: fails AA. Used by most small captions | rgb(98,106,122): 5.12:1 on bg, 5.44:1 on card, 4.52:1 on divider |
| U2 | HIGH (R-25) | Filled blue buttons in dark mode, e.g. `HomeScreen.kt:401`, `StoreProfileComponents.kt:322` | White label on rgb(80,150,255) = 2.94:1 | Dark-mode filled-button fill rgb(37,99,235): white label 5.17:1, button vs card 3.14:1. Links/text blue unchanged |
| U3 | HIGH (R-02) | 11 string literals with `—`: `NativeLoginOverlay.kt:631,834`, `BuyerActions.kt:699,1338`, `JajaninView.kt:1462`, `ProductFormScreen.kt:443`, `NativeProductFormOverlay.kt:318`, `SellerActivationDialog.kt:125`, `InboxActions.kt:123,127`, `BuyerOrderScreens.kt:53` | Em dash in UI copy; "HABIS — Stok X sedang habis." repeats itself in caps | Rewrite with colon/comma, e.g. "Stok X habis.", "Ketik NIS, nama dan kelas terisi otomatis", "Opsional: bahan utama"; empty pickup code shows "-" |
| U4 | MEDIUM (R-06) | Uppercase section labels at 9.5/10/11f: OMZET HARI INI, PESANAN AKTIF, KODE PENGAMBILAN, RINCIAN ITEM, LAINNYA, INFORMASI WARUNG, KODE AMBIL, JADWAL AMBIL, PEMBAYARAN MIDTRANS | Three different sizes for the same role, 9.5f is below comfortable reading size | Sentence case ("Omzet hari ini"), one size 11f, same weight and color everywhere |
| U5 | MEDIUM | `feature/chat/ChatRoomDialog.kt` header (your screenshot `media_1796477351594`) | Long store/buyer name + badges run into the "Notif Aktif" chip | Title ellipsizes before the chip with a fixed gap; verify on emulator first, skip if already fixed |
| U6 | LOW (R-11/one system) | "+ Tambah" buttons: 11f on Home, 10f on Store Profile | Same action, two sizes | One size (11f) and same corner radius |

Not in scope: layout restructuring, new components, icon swaps, navigation, dock, onboarding art.

### Task 4: Apply approved U-items

- [ ] One commit-sized change per approved item. Hit-rect keys (`bounds.put*`) untouched; `git diff` must show no change to any `hit ==` / `startsWith(` handler.
- [ ] Re-run contrast numbers for U1/U2 with the final colors.
- [ ] Emulator before/after screenshots for each touched screen, light and dark.

### Task 5: Final verification and review

- [ ] `./gradlew testDebugUnitTest lintDebug assembleDebug`, report exact test counts from `app/build/test-results`.
- [ ] Diff review (superpowers:requesting-code-review): confirm only test files, `CartPricing.kt`, color/size/string edits changed.
- [ ] No commit or OTA unless you ask.
