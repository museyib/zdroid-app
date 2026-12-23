# zdroid-app

The new Android app for ZDroid, built against `zdroid-api`. The legacy app (`client/`) stays in use, and the two install side by side: this one is `az.inci.zdroid`, the legacy one `az.inci.zdroid`.

- Kotlin, Jetpack Compose (Material 3), Retrofit + OkHttp.
- **Android 6.0 (API 23) and up**, the same minimum as the legacy app. Compiled against API 37.1 (the libraries need it), targets API 36.
- **Barcode scanner devices.**
  - **Urovo:** the built-in reader is used through Urovo's `android.device.ScanManager`, as the legacy app did. The side scan keys (key codes 520–522) start and stop a read, and the result arrives as a broadcast. The Urovo library (`app/libs/platform_sdk_v4.1.0326.jar`) is only compiled against, because Urovo devices have it in their system image. On other devices the app detects that it is missing.
  - **Any scanner set to keyboard output** (Zebra, Honeywell, Urovo in keyboard mode, Bluetooth guns) also works. A burst of fast keystrokes ended by Enter is taken as a scan, and normal typing is not.
  - Every reader feeds one stream (`ScanHub`), which the screen in front collects.

## What it does so far

| Screen | |
|---|---|
| Sign in | `POST /api/v1/auth/login` with the device's `ANDROID_ID`, Phone/Tablet and the app version |
| Home | A top bar with the user id, Settings and Exit (asks "Çıxmaq istəyirsiniz?"). Two collapsed cards, tapped open for details: the profile (`GET /api/v1/me`) shows company / branch · warehouse, and opens to sales units and price code; **Data on this device** shows when the data was last checked, or how many datasets are missing, with Seç… and Yenilə, and opens to rows and time per dataset. Sync problems and unsent documents always show. Below them, one menu of icon tiles in sections (`ui/home/HomeMenu.kt`): **Satış** (orders, van sales, returns, payments, customers, order and request statistics), **Anbar** (counts, transfers, transfer statistics, goods, price check, labels, stock movement, deleted picks), **Hesabatlar** (turnover, targets, customer balances, transactions and sales, and "Satış əmsal hesabatı") and **İdarəetmə** (approvals, exchange items, credit limits, "Müqayisəli artım faizi"). Legacy's separate server-built "Hesabatlar" list is gone: the app places each entry, and `GET /reports` only says which report entries the user may open. Until that list arrives, or offline, the saved profile's permissions decide; the web report waits for the list, which carries its address. Tiles are 3 across on a phone, up to 6 on a wider screen. The scanner test moved to Settings. Icons are a few Material Icons copied into `ui/common/ZIcons.kt` (Apache 2.0), because the full icon library would add several MB to an APK that is not shrunk. |
| Satış sifarişi / Satış qaiməsi / Satışdan qaytarma | Lists of the device's orders, van sales and returns; **Yeni** writes a new one, **Hamısını göndər** sends what is saved. Van sales appear only for users whose own warehouse differs from the order warehouse (legacy isHotSale). |
| Ödənişlər | Payments collected from customers: invoice payments and deposits, with **Ödəniş məlumatları** (what the user collected, from the server, for a date range). |
| Fiziki inventarlaşma | Stock counts assigned to the user: **Serverdən yüklə** takes one onto the device, scanning counts it, **Qeydə al və göndər** uploads the result. Normal and blind ("Kor") counts in one list. |
| Anbar transferləri | Transfer requests between the user's own warehouse and another one, either way, written offline and sent like sales documents; **Anbar dəyəri** shows the warehouse's value limit. |
| Transfer statistikası | The ERP's transfers into and out of the user's warehouse: counting a shipment as it arrives, then **Mədaxil et**; **Sifarişə çevir** and **Məxaricə çevir** on the supplying side. Online. |
| Sorğu statistikası | Open sale requests of the user's warehouse and sales units: add items (**Mallar**), change or delete lines; branch managers turn a request into an order (**Sifarişə**) or cancel it. Online. |
| Təsdiqləmələr | Order approvers only: sale and transfer orders awaiting approval, with line changes, **Təsdiqlə** and **Ləğv et**. Online. |
| Hesabatlar | The legacy report menu, as the server lists it for the user: turnover, monthly and yearly targets, customer balances and transactions, order status (cancelling orders refused in picking), sales activity, sales per category, stock movement, deleted picks, exchange items. Online. |
| Satış əmsal hesabatı | A web report the API serves narrowed to the user's sales units (`GET /reports/sales-ratio`), shown in an in-app WebView rather than the browser, because every request needs the user's token. The page's requests for product details go through the API client; it can reach nothing else. The page's CSV download and print buttons do nothing in the WebView. Online. |
| Items | Item search on the device's data (name, code, brand, any barcode), with sort, prices in the user's price list, and the item card: barcodes, every price list, notes, and online **Şəkil** and **Say** |
| Customers | Search by name or code; one row per customer and sales unit, with balance and credit limit. A "Təmsilçi" choice (searchable, code - name) narrows the list to one sales unit when the device holds customers of more than one. Tapping one shows price code, tax code and open invoices. |
| Hesab (on a customer) | The customer's account per sales unit over a period, credit limit and targets (changed by those allowed), open credit-memo requests, and recording the delivery point from the device's location. Online. |
| Qiymət yoxlaması | Shelf price against the user's price list; the ERP logs the check. Online. |
| Barkod/Qiymət çapı | Scan the labels to print and send the list to the ERP. Online. |
| Scanner test | Lists every barcode read and which reader read it; a barcode can also be typed in |
| Settings | Server address; app version, device id and scanner type; "Proqramı yenilə", "Loqlar", "Bazanı sıfırla"; the terminal parameters ("Parametrlər", read-only) |

**Offline master data** (slice 2) lives in a local Room database (`zdroid.db`):
- **Datasets:** warehouses, items with prices, barcodes, customers and open invoices.
- **Downloads:** each dataset is requested with its stored ETag. Unchanged data costs a 304 and nothing is rewritten; changed data replaces the stored copy in one transaction.
- **Failures:** a failed dataset keeps its previous copy and doesn't stop the others. While the van warehouse has unfinished documents the API refuses the catalog (409 `open_documents`), and Home lists those documents.
- **Automatic update:** opening Home updates the data when it was last checked more than 15 minutes ago, or when the data belongs to a different user. Another user's data is cleared first, because what a user may see depends on the user.
- **Price changes:** before a new sale the app asks `/sync/status` and, when prices changed, makes the user update first, as legacy did.

**Language.** The app is in Azerbaijani, using the legacy app's wording (`res/values/strings.xml`). The API answers in English, so the app maps each error `code` to an Azerbaijani message (`ui/common/UiText.kt`). The exception is `erp_rejected`, where the ERP's own message is shown as it is.

**Sales documents** (slice 3) follow the legacy rules:
- **Customer.** The customer row also fixes the sales unit. Orders and van sales offer only customers with credit left.
- **Subunits.** The customer list on the device holds every unit under the user's PARAM_MANAGER units (the ERP's hierarchy), so a manager can write an order or take a payment for a customer of a subunit. When the customers belong to more than one unit, the customer lists of documents, payments and Customers get a searchable "Təmsilçi" filter (all, or one unit); it is shared by the three lists and kept until the app closes.
- **The unit a document or payment is booked to** (legacy's sales-unit spinner, narrowed): the "Təmsilçi" button in the header offers the customer's assigned unit (SBE_BP), chosen at first, so working for a subunit books to that subunit, and the manager's own units (PARAM_MANAGER). Balance, credit limit and price list stay the customer row's; only the unit sent (`salesUnitCode`) changes. Changing the customer goes back to the customer's unit. A document keeps the choice (`bookUnitCode`, database version 5); a payment takes it when saved. Names come from the device's customers, completed from `GET /api/v1/sales-units` when online (else the code alone). The API accepts any unit of the user's hierarchy.
- **Prices.** The price comes from the customer's price code, and the discount starts at the price list's maximum. Discount and discounted price follow each other.
- **Sales level.** While an order or van sale is written, the line dialog shows "Səviyyə" (Brend, Çeşid or Qeyri Çeşid; the ratio itself is not shown) and follows the discount, the discounted price and "ƏDV-li"; each line shows its own. The app asks the server for an item's cost and limits once per open document (`/sales-levels`), when the item's dialog opens or, for the lines of a draft, all at once; the level is then calculated on the device, with no request while typing. Offline the dialog says "yoxlamaq mümkün olmadı" and the document can still be written; opening the dialog again asks again. Not in returns or saved documents. For levels without a connection see "Option: sales levels offline".
- **Adding several items.** The item list of a document, a transfer and "Mallar" (adding to a request) stays open after an item is added (search text and position too) and says "Əlavə edildi: …", until "Geri" or the phone's back button closes it.
- **Same item twice.** Adding an item that is already in the document adds to its line, unless "Yeni sətir kimi əlavə et" is ticked.
- **Checks.** Van sales are held to the van's stock, minus what other documents on the device already hold. Orders and van sales are held to the customer's credit.
- **Over the discount limit.** A van sale above the maximum discount gets the legacy warning, and the server decides whether it needs approval.
- **ƏDV and payment.** "ƏDV-li" gives V18. The payment method is chosen on saving, with the legacy warning.
- **Returns.** A return is split over the customer's past sales of the item (`/customers/{code}/returnable-sales`, online). The legacy "Artıq qaytarma" and duplicate rules apply.
- **Blocked new documents.** Before a new order or van sale the app asks `/sync/status`. If prices or stock changed since the download it refuses, as legacy did ("Malları təkrar yükləyin!"). If the server can't be reached it lets the user go on.

**Sending.** Saving fixes the document's request and a fresh `Idempotency-Key`, and every retry sends exactly that, so a retry never creates a second document.
- **Accepted:** the document is marked Göndərildi and kept 30 days for reference.
- **Refused for a reason the user can fix** (ERP rule, scope, validation): Qəbul edilmədi, with the message. The user corrects it and saves again, which gives it a new key.
- **Outcome unknown** (no connection, server error, busy): the document stays queued and locked, because the ERP may already have it. It is sent again on the next send or Home update.
- **When it happens:** on saving, with "Hamısını göndər", and on Home's update, which sends before downloading.
- **What is not built yet:** background sending (WorkManager), printing, and camera scanning.

**Payments** (slice 4) follow the legacy screen:
- **Choosing the customer.** Pick a customer row (which carries the sales unit). The screen lists the customer's open invoices from the device.
- **Amounts per invoice.** Tap an invoice to enter an amount ("Məbləği daxil edin"). The "+" button fills in what is still open on it. Entering again replaces the amount, and a long press removes it.
- **Deposit.** "Ödəniş et" enters a deposit, one per customer.
- **Totals.** Ödənməmiş / Ödənmiş / Qalıq məbləğ, Cari depozit and Balans are shown as in legacy.
- **Validation.** An amount must be above zero. Legacy accepted zero and negative deposits.
- **Already applied amounts.** An invoice's maximum leaves out what other payments on the device already apply to it, until open invoices are downloaded again.
- **Currency.** As in legacy, payments are in AZN at rate 1 (STD), with the invoice's own currency copied into the request.
- **Sending.** "Qeydə al və göndər" queues the customer's invoice payment and deposit and sends them by the same rules as sales documents: fixed request and key, safe retries, and locked while the outcome is unknown. A refused payment shows its reason and can be reopened with "Düzəliş et".
- **Legacy bugs not copied.**
  - "Depoziti sıfırla" clears only this customer's deposit; legacy cleared every customer's.
  - "Ödəniş məlumatları" uses the chosen dates; legacy always used today.
  - A failed send never deletes a payment.

**Stock counts** (slice 5) follow the legacy "Fiziki inventarlaşma" screens:
- **Taking a count.** "Serverdən yüklə" lists the counts assigned to the user (`GET /stock-counts`, the last year by default, with search). Choosing one marks it in progress in the ERP (`/start`) and stores its lines on the device, counted 0 as in legacy. A count already on the device is opened as it is. Legacy had two menu entries, normal and blind; the API returns both, so there is one list and blind counts are marked "Kor".
- **Counting.** Each scan adds 1 to the item's line. The scanned code is matched to the line's barcode, any barcode of the item on the device, or the item code. Tapping a line sets the counted quantity ("Sayılmış"); zero is allowed. The last changed line is shown first and highlighted. A search field narrows the lines.
- **Blind counts.** The expected quantities are never shown (the API leaves them out). Items not on the count are taken from the device's catalog, by scanning or with "Mal əlavə et" (legacy "Mal seç"). Only in blind counts can a line be deleted, as in legacy.
- **Normal counts** refuse items that are not on them ("Mal tapılmadı").
- **Sending.** "Qeydə al və göndər" fixes the result (every item counted above zero, once, as legacy sent it) and uploads it with `PUT /stock-counts/{trxNo}/result`. The same rules as sales documents apply: refused counts (for example 409 `stock_count_closed`) show the reason, and an unknown outcome keeps the count queued. Unsent counts are also sent by "Hamısını göndər" and Home's update.
- **Changing a sent count.** The upload replaces the earlier one, so "Düzəliş et" is always offered on a saved or sent count. A sales document stays locked once a send was tried; a count does not need to.
- **Deleting** (long press in the list):
  - A count never uploaded is given back to the ERP first (`/release`, legacy "reverse"), which needs the server. A count the ERP has closed or no longer assigns to the user is deleted without that.
  - A count whose result may already be in the ERP is only removed from the device.
  - A count waiting for the outcome of a send cannot be deleted.
- **Per user.** Counts belong to the user who took them; another user signing in on the device does not see or send them.
- **Not copied from legacy:** the camera scan button.

**Warehouse transfers** (slice 5) follow the legacy "Anbar transferləri" screen:
- **Starting one.** "Yeni" asks for the direction and the other warehouse:
  - "Anbardan" brings goods from the chosen warehouse into the user's own (`PARAM_WHS`); "Anbara" sends them out of it.
  - The choices are the user's warehouse list from the ERP. "Bütün anbarlar" offers every warehouse downloaded to the device.
  - As in legacy there is one open transfer per warehouse pair, so choosing the same pair again opens it.
- **Lines.** Scan an item or choose it with "Mal əlavə et", then enter the quantity. The same item again adds to its line, as in legacy. Lines can be changed (tap) and deleted (long press).
- **Stock check** ("Say düz deyil"):
  - **Out of the user's own warehouse:** the device's catalog stock, less unsent transfers out of it and van sales not yet in the catalog.
  - **Out of another warehouse:** that warehouse's stock from the server (`/stock`), loaded when the transfer opens. When it cannot be loaded, the screen says so and the quantity is not checked; the ERP decides.
  - Legacy checked a scanned item against the user's own stock in both directions.
- **Van sales** now also leave out what unsent transfers take out of the van, so the same goods cannot be sold and transferred.
- **Sending** works as for sales documents: a fixed request and `Idempotency-Key`, safe retries, locked while the outcome is unknown, and "Düzəliş et" for refused ones. Reopening a transfer when another one of the same pair is open joins the two, keeping one per pair.
- **"Anbar dəyəri"** shows the value limit of the user's warehouse and how much is still free (`/warehouse-transfers/amount-limit`), online. Legacy showed the server's raw text.

**Transfer status** (slice 6) follows the legacy "Transfer Statistikası" screens. It works online only: every change goes straight to the ERP, under the document's lock.
- **The list** (`GET /transfers`) shows the transfers of the user's warehouse, split as in legacy into "Giriş" (into it) and "Çıxış" (out of it). Each row shows the other warehouse, the stage ("Sorğuda", "Sifarişdə", "Məxaricdə"), the loading status of a shipment, and the picking progress of an order. Orders not yet approved are marked "Təsdiq gözləyir". The search matches the document number and the other warehouse. The list reloads whenever the screen comes back into view, as in legacy.
- **The transfer** shows its lines with the quantity and "Yığılmış say". Whichever step the user's side may take is offered as a button, with legacy's question before it:
  - **"Mədaxil et"** on an open shipment into the user's warehouse. If some lines were counted short, the question says how many.
  - **"Sifarişə çevir"** on a request for the user's warehouse's stock.
  - **"Məxaricə çevir"** on an approved order out of the user's warehouse.
  - All three need a warehouse of the user's own that differs from the order warehouse (legacy `isHotSale`). The server checks the same rules again. A message from the ERP's procedure is shown as it is.
- **Counting a shipment on arrival:** the receiving warehouse scans an item (its barcodes on the shipment, its code, or any barcode on the device) or taps a line, then enters what arrived, at most the shipped quantity. An empty count means all of it, as in legacy. Each count is saved in the ERP at once.
- **Locks.**
  - A transfer the user can change is locked while its screen is in view, and released when the user leaves it or puts the phone away (legacy did the same). If someone else has it open, the lines are shown read-only with legacy's "Sənəd … tərəfindən bloklanıb: …", and "Yenilə" tries again.
  - Legacy locked every transfer it showed. A transfer the user can only look at is now opened without the lock, so ERP users are not kept out of it.
- **Not copied from legacy:** the "Ləğv et" button on approved orders. The current service has no action behind that button: it was probably removed on the server at some point while the button stayed in the app. Kept here for reference (see the API README).

**Approvals and open requests** (slice 7) follow the legacy "Təsdiqləmələr" and "Sorğu Statistikası" screens. Both work online, with document locks like transfer status. One document screen serves sale orders, transfer orders and sale requests.
- **Who sees what.**
  - "Təsdiqləmələr" is on Home for order approvers only (`order-approver` in `/me`), as legacy's server-driven menu did. It lists sale or transfer orders awaiting approval ("Satış" / "Transfer"), reloads on switching and on coming back, and highlights orders flagged in the ERP, as legacy showed them in red.
  - "Sorğu statistikası" is on Home for everyone. It lists the open requests of the user's warehouse and sales units, with the customer's balance and remaining credit limit, and marks requests from the web shop.
- **Lines.** Tap a line to change it, long-press to delete it.
  - On sale orders and requests the line has a quantity, a discount and the discounted price. Changing either the discount or the discounted price updates the other, as in legacy. The P01 maximum discount is shown, and a line over it is marked, but it is not enforced, as in legacy: approving discounts is the approver's job.
  - Transfer order lines change their quantity only. They also show the target warehouse's stock, sales and transfers.
  - Every change comes back from the ERP with the lines as stored. The server refuses to delete the last line; cancel the document instead.
  - Order lines are changed by approvers; request lines by anyone who sees the request, as on the server.
  - The discount stops at 99.999%: the ERP procedures cannot store 100.
- **"Mallar" on a request** adds an item, picked from the device's items or scanned. Legacy had the button, but a reversed check meant it never sent anything (see the API README).
  - The server prices the line from the request's own price list, shown under the header ("Qiymət siyahısı"), not the user's. The dialog shows the device's price from that list as a preview, and the discount starts at the list's maximum, as in legacy.
  - An item already on the request is refused; change its line instead. The new line is highlighted when the lines come back.
- **Actions,** each asked first with legacy's question: "Təsdiqlə" and "Ləğv et" on orders (approvers); "Sifarişə" and "Ləğv et" on requests (branch managers, `PARAM_BRANCH_MANAGER`). After one, the screen says what happened and goes back to the refreshed list.
- **Locks.** A document that can still change is locked while its screen is in view, as for transfer status. One no longer awaiting approval or open is shown read-only, without the lock.
- **Totals** under a sale order or request are "Məbləğ", "Endirim %" and "ƏDV", worked out from the lines as legacy did.
- **Not copied from legacy:**

  - Cancelling orders refused in picking (`/refused-orders`). It belongs to the order status report and comes with the reports.

**Reports** (slice 8) follow the legacy "Hesabatlar" menu. They are read online, nothing is kept on the device.
- **The menu** comes from the server (`GET /reports`), so each user sees the reports they may open, in legacy's order. "Sorğu Statistikası", "Transfer Statistikası" and "Təsdiqləmələr" open the screens the app already has. "Kredit limiti təyin et" opens the customers, to choose one and open their account.
- **One report screen** serves all reports. Each asks for what it needs, then **Göstər**; reports that need nothing chosen first are shown at once.
  - Period: from the first of the month to today, at most a year, checked before asking the server.
  - Sales unit: any unit of the user's hierarchy (`GET /api/v1/sales-units`, the user's units and every subunit, code - name, searchable), or all of them. Offline, only the user's own units. Turnover needs one unit and starts on the first. A unit picked while a report runs (one that runs at once on opening) runs again when the first run ends, so the result always matches the choice.
  - Customer and item are chosen from the device's data; a scanned barcode chooses the item for stock movement.
  - Warehouse (stock movement): the user's own unless another of theirs is chosen.
  - Long lists get a search field; it matches any cell.
- **Results are tables**, as legacy's report screens were: a column per value, numbers right-aligned, the totals in a row under their columns ("Cəmi"), and lines that belong to no column below. A table wider than the screen scrolls sideways; a narrower one widens its text columns. Tapping a column header sorts by it, numbers as numbers; tapping it again reverses. Rows a report marks (refused, cancelled lines, stock going out) are red.
- **Targets** (monthly, yearly) draw the share collected as legacy's bar: red under 50%, yellow under 90%, green up to 100%, blue above, grey with no target (then 100% when anything was collected, and the target in red). Years go back to 2013, as in legacy. The A4 page prints the same table in the screen's order.
- **Order status** shows orders or deliveries per customer ("Sifarişlər" / "Çatdırılmalar"), and opens the customer's documents, then a document.
  - An order refused or cancelled in picking is marked, and its screen has **Ləğv et**. The order is locked while that screen is open, as in legacy. Other documents are shown without a lock; legacy locked every one.
  - Whether an order is refused now comes from the server (`refused`), not from comparing the ERP's status text in the app.
  - The lists reload on coming back, so a cancelled order drops out.
  - Legacy's "Qaiməyə" button on this screen is not there: the legacy app never showed it.
- **Customer balances** (legacy BP Balans): a tap on a row opens that customer's transactions over the same period; a long press opens the customer's account (credit limit, targets); the open credit-memo cell, when not zero, lists them (`open-credit-memo-requests` for that sales unit). Totals are below: opening, closing, debit, credit, targets, open credit memos. The rows start on the closing balance, highest first, as in legacy; a reload keeps the order the user chose.
- **Customer transactions** (legacy BP Əməliyyatları) take a customer, an item from the device's list (or a keyword when none is chosen; a scan chooses the item), and transaction type codes ("17, 19"). The customer and the item can be cleared (✕). With no customer the report lists every customer of the user's units, with a customer column and without the running balance; then an item, a keyword or a type is needed, as legacy said "Müştəri və ya mal seçilməyib!". The entries open the document behind an invoice, order, request, credit memo or delivery. Other entries (cash, bank) have no document view.
- **A document** can be printed on A4 (**A4 çap**) through the device's print service, to a printer or a PDF. The page has legacy's layout (getDocForPrint): number, date, customer, sales unit, warehouse, then code, barcode, name, brand, unit, quantity, price, discount and amount, and the totals. The app builds it from the document report; legacy's server built HTML.
- **E-Qaiməyə çevir** is on the document screen of an untaxed sales invoice paid by bank, as legacy offered it on the transaction list. Asking twice is harmless: the server gives back the open request.
- **Differences from legacy:** amounts are the server's numbers, laid out by the app. Turnover adds up all category rows (legacy took cash and profit from the first). Turnover has legacy's three views and legacy's look: a card per sales unit and the totals on a grey footer, not a table. Kateqoriya shows cash and bank, sales and discount, profit and its percent, then "O cümlədən kateqoriya üzrə satış" with a line per category. İstehsalçı and Brend show the unit with its total, then its producers or brands (a brand summed across producers, as legacy did), units and lines largest first. Switching the view reloads at once. The filter keeps a card whose unit matches, or the lines that match. The print stays a table, with the unit rows in bold in the grouped views. Legacy's "0 = all units" is gone; leaving the unit out means all of the user's.

**Customer accounts** (slice 9) follow the legacy "Kredit limiti" screen (CreditLimitActivity). The customers screen has **Hesab** on the chosen customer; the report menu's "Kredit limiti təyin et" leads there too. Read online.
- **The account** per sales unit over a period (legacy's default: a month up to today): opening and closing balance, debit and credit turnover, credit limit and what is left of it (limit less closing balance), sale and payment targets.
- **Changes:** **Kredit limitini dəyiş** for credit-limit editors (the server says who), **Satış hədəfini dəyiş** and **Ödəniş hədəfini dəyiş** for branch managers, as legacy showed them. Amounts: not negative, at most two decimals. A refusal stays in the dialog with its reason.
- **Open credit-memo requests** and the **delivery point** are on the same screen. **Koordinat əlavə et** asks for the location permission, takes one fix from GPS (or the network when GPS is off, at most 30 seconds), shows it and saves it only when confirmed. Legacy saved whatever it last had, without asking, and left the screen at once. Saving also gives back credit limits the ERP held until the location was recorded, so the account reloads.
- **Links** to the customer's transactions, open orders and deliveries reuse the report screens.
- Legacy's main menu also had "Koordinat əlavə et" as its own entry, with a customer chosen first; here it is on the customer's account.

**Store tools** (slice 10), online:
- **Qiymət yoxlaması** (legacy CheckPriceActivity): scan or type a barcode, type the shelf price, **Qiymət yoxlaması**. The price list is the user's `PARAM_PRICE_CODE`, shown on the screen. The ERP logs every check, so scanning alone checks nothing. The answer is green when the price is right, red with the ERP's explanation when not. **Qiyməti təmizlə** empties the price after a right one. The device's items name the scanned barcode.
- **Barkod/Qiymət çapı** (legacy BarcodesForPrintActivity): each scan adds a label or one more of it; tapping a row changes the count (1–1000) or deletes it. **Göndər** replaces the user's list in the ERP, which prints it. After a full send the list is emptied, as in legacy. Barcodes the ERP does not know are marked and the whole list stays, because the next send replaces the list again and must carry the known ones too.
- The legacy camera scan button is not copied; scans come from the device's scanner.

**Printing** (slice 11): **A4 çap** sends a page to the device's print service, to a printer or a PDF, as legacy did with a WebView. The app lays every page out itself (`DocumentPrint`, `A4Print`); legacy built some on the server.
- **A document** from the document report: legacy's getDocForPrint layout (see slice 8).
- **A sales return** on its screen, for the customer to sign: legacy's "Satışdan geri qaytarma", lines in the order of the invoices they come from, with gross, discount and net. Legacy printed only returns among the device's documents.
- **A count list:** item, quantity, counted and difference. A blind count prints without the expected quantities and the difference, which legacy would have shown.
- **A transfer** from transfer status: the warehouses, the date, item and quantity, and the arrival count when there is one.
- **Any report**, with what it was asked for (customer, period, unit…), each row as on the screen, and the totals. Legacy printed only customer balances and customer transactions.
- The receipt-printer print (Bluetooth) is not copied: in legacy it never worked.

**Item info** (gap list, step 1). Legacy's item dialog (GoodsActivity, TransferGoodsActivity) is back in every item list:
- **Opening it:** long press a row, or its **Info** button, in the item list of sales documents, request lines ("Mallar"), approvals, counts, transfers and the stock-movement report. A tap still chooses the item. On the Mallar screen the card that a tap opens has the same buttons.
- **What it shows:** name, code, brand and notes from the device. **Şəkil** opens the item's photos on the whole screen: swipe or tap a thumbnail to change photo, pinch to zoom (while zoomed, dragging moves the photo instead of changing it). `GET /items/{code}/images` lists them; each is downloaded once, when it or its thumbnail comes into view (`GET /items/{code}/image?number=n`). Legacy showed only the main photo. **Say** lists the warehouses that hold the item, as legacy's "Anbar: kod - ad / Say: n", or "Anbarda yoxdur." (`GET /items/{code}/stock`). It asks about the user's own warehouse, order warehouse and `PARAM_WHS_LIST`; legacy asked about the list only.
- **Lists:** "Sırala" by name, code or stock (stock highest first) and **Tərsinə**, kept for every item list while the app runs. The search matches any part of the name, code or brand, and the main or any extra barcode exactly; it shows the first 200. Rows show the price: in a sales document the document's price list, on Mallar the user's.
- **Stock on rows** is shown only when the user's `PARAM_QTY_VISIBLE` is 1, as in legacy (on `BMSB1_T` 318 users have 1 and 2 have 0). Lists where the quantity is the point (transfers, approvals) still show it.

**Database.** Since slice 3 the database holds unsent documents, so schema changes go through migrations. The schemas are kept in `app/schemas`, and a test checks the hand-written migration against them. There is no destructive fallback.

**Android 6–7.** `java.time` is provided through core library desugaring.
**Session:** every request sends `X-App-Version`; the API answers 426 to versions it no longer supports. Requests carry the access token (valid 15 minutes). A 401 renews the token once with the refresh token (valid 30 days) and repeats the call. If the renewal is refused, the app returns to sign-in. Tokens are kept in the app's private storage and cleared on sign-out.

**Server address:** debug builds default to `http://10.0.2.2:8040`, which is the host computer as seen from the Android emulator. Change it on the settings screen. Only debug builds allow plain HTTP; release builds need HTTPS.

## Build

Needs JDK 17+ and the Android SDK (path in `local.properties`, which Android Studio writes).

```powershell
$env:JAVA_HOME = "C:\Users\museyib\.jdks\corretto-21.0.13.1"
.\gradlew.bat testDebugUnitTest assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

The launcher icon is legacy's (`logo_bms.png`, copied into `res/mipmap-ldpi|mdpi|hdpi/ic_launcher.png`; legacy has no larger sizes, so it is scaled up on dense screens).

**Release build.** It needs the API's HTTPS address, which a fresh install starts with (still changeable on the settings screen); without it the build stops. Release builds refuse plain HTTP.

```powershell
.\gradlew.bat assembleRelease "-Pzdroid.releaseServerUrl=https://<api-host>"
```

The address can also go in `gradle.properties` as `zdroid.releaseServerUrl=…`. To sign the APK, put a `keystore.properties` next to `settings.gradle.kts` (it and keystores are git-ignored):

```properties
storeFile=zdroid-release.jks
storePassword=…
keyAlias=zdroid
keyPassword=…
```

Without it the APK is written unsigned (`app-release-unsigned.apk`). Keep the keystore safe: every later update must be signed with the same key. Raise `versionCode` in `app/build.gradle.kts` for each release; the API's `zdroid.app.min-version` can then turn older versions away (426).

## Gaps against legacy

A screen-by-screen comparison (December 2026) found these legacy features missing or only partly copied. They are in the planned order; done ones are struck out. Left out on purpose and therefore not listed: the receipt printer, "Qaiməyə", "Ləğv et" on transfer status, the separate location menu entry, locking every viewed order, and the driver build.

1. ~~Item dialog (brand, notes, Şəkil, Say), prices on item rows, sorting, wider search, `PARAM_QTY_VISIBLE`.~~
2. ~~**Customer balances report:** tap a row for the customer's transactions, long press for the credit-limit screen, tap the open credit memos for their list; totals; sort by column.~~
3. ~~**Targets:** totals of customer transactions and of monthly and yearly targets ("CƏMİ"); coloured progress; target years back to 2013.~~
4. ~~**Customer transactions:** the transaction-type filter, an item picker, all customers at once.~~ The archive switch is not needed for now (decided 2026-12-17). Legacy pointed the whole service at an archive SQL Server; adding it later needs a second connection in the API (its address, and which reports it serves).
5. ~~**Turnover report:** by producer, and by brand grouped per sales unit with a total per unit.~~
6. ~~**Document view:** line count, discounted price, discount amount, warehouse name. Approval lines: the line amount.~~ The document opened from a report shows the warehouse as "code - name" and "Sətir sayı", and its lines as a sortable table as legacy's order details: code, name, quantity, price, discount %, discounted price (4 decimals), discount amount and amount, with totals. Priced approval lines show their "Məbləğ" (quantity × price less the line's discount).
7. ~~**Deleted picks:** brand, pick status and sales unit; check that a row of a non-sales order does not open a document that cannot be shown.~~ (done with the tables: only sales documents open)
8. ~~**Profit % (M%)** in the line dialog, on lines and in the total.~~ No API work was needed: the unit cost is the `M01` price list ("Maya dəyəri"), which the catalog already brings, as legacy read it. M% = (amount at the discounted price − quantity × M01) ÷ amount × 100: live in the line dialog ("Mənfəət (%)", 4 decimals), under each line ("M: x%") and in the footer ("M(%)"), 3 decimals; not in returns. Unlike legacy, an item without an M01 price shows no M% and is left out of the document's, instead of counting as cost 0 (legacy's 100%).
9. ~~**Order warehouse stock** while writing an order, and hiding items with no stock in van sales.~~ Opening the item list of an order loads the order warehouse's free stock (`/stock?warehouse=`, the same view as legacy's synced `WHS_LIST_QTY`): as in legacy, only items that warehouse holds are listed, with its quantity on the row and "Saya görə" sorting by it. Legacy had it from the sync and worked offline; offline the app lists the whole catalog with a red note. Van sales list only items the van has (quantity above 0); returns list every item.
10. ~~**Customers:** the location on the list with "open in Maps"; the credit limit on the row.~~ Each row shows the balance and "Limit", and legacy's location line: "lat, lon" in blue and underlined, opening Google Maps (legacy's address), or in red "Koordinat təyin edilməyib" or "Şəbəkə yoxdur". All locations come in one call (`/customers/locations`; legacy asked once per row), read again on every visit so a location just added shows.
11. ~~**Transfers:** list only items the source warehouse holds; a scan on the transfer list adds to the matching transfer.~~ The item list of a transfer shows only what the source holds: out of the own warehouse the items in stock on the device, out of another one the items with stock in the server's figures for it (sorted by them under "Saya görə"); while that stock is loading or when it cannot be loaded, the whole catalog. A scan on the transfer list opens the item with a quantity and legacy's direction and warehouse choice (remembered for the next scan); it goes into that pair's open transfer, or a new one, held to the source's stock as in the transfer screen. A transfer opened only for a scanned item that does not fit is removed again.
12. ~~**App:** in-app update, a log viewer, camera scanning, choosing what to sync, terminal parameters in Settings, database reset.~~
    - **Update:** Home checks quietly once per start, and Settings has "Proqramı yenilə" ("Yeni versiya yoxdur." when there is none). The APK comes from `/app/releases/latest/apk` (signed-in devices only, unlike legacy's open `~/app/ZDroid.apk`). Before the system installer opens, the app checks the downloaded file is `az.inci.zdroid` at the published version code. From Android 8 the user allows installs from ZDroid once. The installer itself refuses an APK signed with another key, so every release must be signed with the same keystore.
    - **Log:** `filesDir/logs/zdroid-<date>.log`, kept 7 days, holding crashes, failed API calls (method, path, status, error code; never bodies or tokens), refused updates and database resets. "Loqlar" in Settings reads, shares or deletes it.
    - **Camera:** "Skan (kamera)" sits on every screen that takes scans and uses Google's code scanner in Play services (legacy used Play services vision). It needs no camera permission; the first use may wait while Play services downloads the scanner.
    - **Sync:** "Seç…" on Home's data card ticks sending documents and each dataset; "Yenilə" still does everything.
    - **Parameters:** the ERP's terminal parameters from `/me`, read-only, with hidden ones left out and the rest in display order. Legacy let a long press change a non-read-only one on the device only; here the ERP's value is what the API uses, so a device-side edit would change nothing and was left out.
    - **Reset:** legacy's password ("ZDBAdmin") clears every table on the device; it warns first when unsent documents would be lost.
13. ~~**Small:** a confirmation before deleting a label; sounds on the price check and labels; the second "DİQQƏT!!!" confirmation of the payment method; van-sale draft deletion; "Müqayisəli artım faizi".~~
    - Deleting a label asks "Silmək istəyirsiniz?" first.
    - The price check and labels play legacy's error sound (`serror3.ogg`) on a wrong price, a failed check or send, unknown barcodes and a full list. Every scan already beeps, as legacy's success sound did.
    - Saving a document asks for the payment method, then again under "DİQQƏT!!!" with nothing ticked and the red warning. The second answer is saved, as in legacy.
    - Van sales (normal and over-discount) cannot be deleted, as in legacy ("Silmək olmaz"); they can still be changed and sent. Decided 2026-12-17.
    - "Müqayisəli artım faizi" is back in the reports menu for order approvers. It opens the web report in the browser; the API supplies the address. Decided 2026-12-17.

## Option: sales levels offline

Put off on 2026-12-23. Today (option B) an item's cost and level limits are asked for when it is opened, so the level needs a connection at that moment. Option A would download them for the whole catalog. Look at it again if managers need the level while writing documents offline, such as van sales on the road.

**How it would work**
- **API:** the catalog download, or a dataset of its own with an ETag, carries each item's `unitCost` (`M03`), `low`, `high` and `atLow`: the same fields `POST /sales-levels` gives now. The class file and the limits stay on the server.
- **App:** the fields are stored with the catalog by "Yenilə". `SalesLevels.follow` would read them from the database instead of the API; the calculation (`LevelLimits.level`) and the screens stay as they are.

| | A. Download with the catalog | B. Ask when the item is opened (built) |
|---|---|---|
| Requests while typing | None | None |
| Requests per item | None | One per open document |
| Works offline | Yes | No |
| Freshness | As of the last "Yenilə", like prices and M% | As of opening the document |
| Work | API, app and a database upgrade | Done |

**To settle first**
- **Stale limits.** `/sync/status` makes the user update when price lists change, which should cover `M03`; it does not know about a changed class file or limits. Those would need a version of their own in the check.
- **Cost on the device.** `M03` of the whole catalog would be stored on the phone. `M01` already is, for M%.
- **Database upgrade** (version 5 to 6). Five `MigrationSqlTest` tests fail because the schema files they read (2.json, 3.json, 4.json under `app/schemas/az.inci.zdroid.data.local.ZDroidDatabase`) are missing. Restore those first, so the upgrade can be tested.
- **Size.** Check that `SP_TRANSFORM_PRICE_LIST_ALL` already returns the `M03` column; if so, only the limits are new.

## Next slices

1. **On-device trial** against the API on `BMSB1_T`, screen by screen, with users of each kind (sales rep, branch manager, approver, credit-limit editor, store user). Everything so far is tested with a mock server only.
2. **First release:** create the keystore, choose the API's HTTPS address, and build as above (see Build).
