# EREZER Admin Panel

Order, expense and staff management for EREZER: an Angular admin panel on top of a Spring Boot API, with PostgreSQL for data and MinIO (S3-compatible) for product images.

```
ErezerInvoice/
├── erezerbackend/        Spring Boot 4.1 · Java 21 · Maven  (REST API, port 8080; 8081 in dev)
├── erezerfrontend/       Angular 21 · Tailwind 4            (admin SPA, served by nginx)
├── docker/minio/init.sh  Creates the bucket and a least-privilege storage user
├── compose.yaml          Full stack: postgres, minio, minio-init, backend, frontend
├── compose.override.yaml Dev-only host ports (auto-loaded by `docker compose up`)
└── .env.example          Every setting and secret, documented
```

## Quick start

Requires Docker, JDK 21 and Node 24.

```bash
cp .env.example .env                 # defaults work for local development
```

**Option A: everything in Docker**

```bash
docker compose up -d --build
```

Open http://localhost:8088 and sign in with `BOOTSTRAP_ADMIN_EMAIL` / `BOOTSTRAP_ADMIN_PASSWORD` from `.env`.

**Option B: infrastructure in Docker, apps run natively (hot reload)**

```bash
docker compose up -d postgres minio minio-init

cd erezerbackend && ./mvnw spring-boot:run      # http://localhost:8081, dev profile
cd erezerfrontend && npm ci && npm start        # http://localhost:4201, proxies /api to 8081
```

API docs (dev profile only): http://localhost:8081/api/docs/ui

| Service       | Host port (dev) | Notes                                             |
|---------------|-----------------|---------------------------------------------------|
| Admin panel   | 8088            | nginx; serves the SPA and proxies `/api`          |
| Postgres      | 5434            | dev override only                                 |
| MinIO API     | 9010            | dev override only; browsers load images from here |
| MinIO console | 9011            | dev override only                                 |

Ports were picked to avoid other local stacks on this machine (4200, 4300, 5432, 5433, 8080, 9000); change them in `.env` if needed.

## Tests

```bash
cd erezerbackend && ./mvnw verify        # unit + integration tests (Testcontainers starts Postgres; needs Docker)
cd erezerfrontend && npm test -- --watch=false
```

## Architecture notes

### Authentication

- `POST /api/auth/login` returns a 15-minute JWT access token in the body. A refresh token goes into an `HttpOnly; SameSite=Strict` cookie scoped to `/api/auth`.
- **30-minute idle timeout:** the panel signs out after 30 minutes without mouse, keyboard or touch activity in any open tab, and the login page says why. The server enforces it too: a refresh token lasts 30 minutes from its last use (`JWT_REFRESH_TTL`, default `30m`), so a closed browser can't resume later.
- The SPA keeps the access token in memory only. On page load, and shortly before the token expires, it calls `/api/auth/refresh`. That call rotates the refresh token.
- Reusing an already-rotated refresh token after a 20-second grace period (meant for parallel tabs) is treated as theft: every session of that user is revoked.
- Five wrong passwords lock the account for 15 minutes. A password change signs out all other devices.
- **Forgot password** (login page, no email needed): staff enter their email and the request waits for an admin.
  - Admins see the requests at the top of **Staff Management**, with a count on its menu item. **Set new password** opens the usual reset dialog; the admin gives the new password to the person, who can change it after signing in. **Dismiss** closes a request without a change.
  - The answer on the login page is the same whether or not the email has an account, so nobody can probe which emails exist. Asking again doesn't add a second request.
  - Setting the password signs the account out on every device and lifts a lockout.
- The first admin comes from `BOOTSTRAP_ADMIN_*` and is created only when no admin exists yet.

### Permissions

- `ADMIN` has every permission. A `MODERATOR` or `EMPLOYEE` has only what an admin grants, from the catalog in [Permission.java](erezerbackend/src/main/java/com/erezer/admin/security/Permission.java).
- An admin can give a moderator **every** permission, including courier settings, the size list and *Manage staff and permissions*.
- **Changing a section includes seeing it:** e.g. *Add and edit assets* also gives *View assets*, and order actions (edit, status, notes, dates, exchanges, returns, sending to courier…) give *View orders*. The staff form shows these as "(included)". This applies to existing accounts too, from their next request.
- **A moderator or employee who manages staff** looks after non-admins only: they can't add or change admins, can't change their own account, and can only give permissions they have themselves.
- Every endpoint is protected with `@PreAuthorize("hasAuthority('...')")`. The frontend's route guards and `*appHasPermission` only hide UI the user cannot use.
- Permissions travel inside the access token, so a change takes effect within one token lifetime (at most 15 minutes).

### Errors

Every API error is RFC 9457 `application/problem+json` with a stable `code` field (for example `INVALID_CREDENTIALS` or `VALIDATION_FAILED` with `fieldErrors`).

### Database

The schema is managed only by Flyway (`erezerbackend/src/main/resources/db/migration`); Hibernate runs in `validate` mode. Never edit a migration that has already run anywhere: add a new `V<n>__*.sql`.

### Invoices and exports

**Who can export:** each Excel export has its own permission, separate from viewing: *Export orders to Excel* (`ORDER_EXPORT`), *Export sold products to Excel* (`SALES_EXPORT`), *Export expenses to Excel* (`EXPENSE_EXPORT`), *Export the monthly sheet to Excel* (`ATTENDANCE_EXPORT`), *Export remote attendance to Excel* (`REMOTE_EXPORT`), plus the existing *Export to Excel* for assets and *Export customers*. Admins always have them; nobody else does until an admin ticks them in Staff Management. Without one, the Export button is hidden and the server refuses the download.

- `GET /api/orders/{id}/invoice.pdf` renders the invoice on the server with OpenPDF. Add `?download=true` to get it as a file download.
  - Page 1 is the invoice itself.
  - From page 2, two product slots per page, each with up to two images side by side. A product with more images continues in the next slot.
- Photos are re-oriented using their EXIF data, flattened onto white, scaled to at most 1600 px and re-encoded as JPEG, which keeps PDFs small. WebP is supported.
- Text uses the embedded Noto Sans fonts, with Noto Sans Bengali for `৳` (both OFL-licensed; see `erezerbackend/src/main/resources/fonts`). OpenPDF does not shape Bangla script, so Bangla names may print with broken conjuncts. Latin text and `৳` print correctly.
- The seller details come from `COMPANY_*` in `.env`. The logo is `erezerbackend/src/main/resources/branding/logo.png`.
- `GET /api/orders/export.xlsx` takes the same filters as the order list and returns every matching order, up to 20,000 rows.

### Expenses

- `GET /api/expenses` takes `q`, `categoryId`, `paymentMethod`, `from`/`to` (expense date) and `minAmount`/`maxAmount`. Besides the page of rows it returns `totalAmount` and per-category totals for **all** matching expenses. `GET /api/expenses/export.xlsx` takes the same filters and adds a total row.
- Expense dates can't be in the future; "today" is the business day in `Asia/Dhaka`.
- Categories are managed in the panel. A category that is already used can only be deactivated, which keeps past records intact. Ten starter categories are seeded by migration `V3`.
- Receipts (a JPEG/PNG/WebP photo or a PDF, up to 10 MB) go to `POST /api/files/receipts` and are attached by id. The real file type is checked from the file's bytes, not trusted from the browser.
- Deleting an expense hides it rather than erasing it, so it and its receipt remain for audits.

### Dashboard: how the numbers are calculated

`GET /api/dashboard/summary?from=&to=` (dates are inclusive business days in Asia/Dhaka; the default is this month so far). The figures are **cash basis** for a cash-on-delivery courier business, and they are checked against a hand-calculated scenario in `DashboardIntegrationTest`.

| Card | Formula |
|---|---|
| Total Revenue | Σ order total of orders **delivered** in the period (what customers paid, incl. delivery charge) |
| Product Revenue | Σ (total − delivery charge) of those orders: product sales after discounts |
| Total Delivery Charge | Σ delivery charge of those orders. It is collected from the customer and paid to the courier, so it is not profit |
| Return Revenue | Returns **recorded** in the period: the full total of parcels refused at the door, and the products' value of returns after delivery |
| Return Product Revenue | Σ (total − delivery charge) of those returns |
| Return Product Delivery Total | Courier cost of those returns: refused at the door → delivery + return charge; returned after delivery → return charge only |
| Refunds | Product value paid back for returns of orders that had been delivered |
| Total Expenses | Σ expenses dated in the period |
| Returned items | Total Returned Items, items whose return charge was **paid by Customer** and **paid by Erezer**, with the charges |
| **Net Profit** (calculated, not shown as a card) | Product Revenue − Refunds − Return Product Delivery Total − Expenses + return charges recovered from customers on refused parcels |

Rules:
- A sale belongs to the day it was **delivered** and stays there. If the customer returns it later, the refund and return charge are booked on the return day, so past periods never change.
- Cancelled orders and orders still in progress count nowhere: no money has moved.
- Product cost is not tracked per item. It reaches profit through the expenses you record (fabric, printing, packaging…).
- The courier's real fee is assumed to equal the delivery charge you set on the order.
- Changes (▲▼) compare with the period of the same length immediately before. Return rate = returns ÷ (deliveries + parcels refused at the door).

### Assets

**Assets menu:** things the shop owns, such as CCTV, tables, chairs, computers and machines. It is kept **separate from expenses on purpose**: nothing here changes the expense totals, net profit, Sold Products or the dashboard.

- **An asset:** name, category (its own list: Furniture, Electronics, CCTV & Security, Machines, Tools, Other; admins can add more), quantity × unit cost = total cost, purchase date, location, serial / model no., warranty until, bought from, payment and reference, notes, a photo and the receipt (photo or PDF). One row covers identical items ("Plastic chair × 6").
- **Status:** In use · Under repair · In storage · Damaged · Sold (with the sale price) · Disposed. Sold and disposed assets leave the asset value but stay on record (filter *Status: All*).
- **Repairs & service:** date, what was done and cost, on the asset's page. The cost stays with the asset ("Spent on repairs") and is **not** an expense. A repair record can be removed; the rest of the history can't.
- **History:** every add, edit (which fields changed), move between locations, status change and repair, with who did it and when.
- **List:** a summary strip for the whole shop (asset value, items, under repair, warranty ending within 30 days; the last two filter the list), plus search, status, category, location, warranty and purchase date filters, and Excel export with a total row.
- **Delete** is a soft delete, like expenses. For things that left the shop, use Sold or Disposed instead.
- **No depreciation:** value = what was paid.
- **Permissions (one per action):** *View assets*, *See costs and prices*, *View history*, *Add assets*, *Edit asset details*, *Change status*, *Add and remove repairs*, *Manage categories*, *Export to Excel*, *Delete assets*. Each includes *View assets*; admins always have all.
  - Without *See costs and prices* every amount is hidden: unit and total cost, asset value, repair costs, sale price, the receipt, amounts inside history lines, and the money columns of the export. Such a user adds assets without a cost (it stays 0 until someone who can see costs fills it in), and editing never changes the cost or the receipt.
  - Without *View history* the History panel is hidden (the repair list stays).
  - When this was introduced, staff who had *Add and edit assets* kept adding, status changes, repairs and categories, and everyone who could view assets kept seeing costs, history and the export.

### Employees

**Employees** holds a record for each person the shop employs: photo, name, contact number, parents and their numbers, addresses, NID number and image, Employee ID, ID card image and any number of salary accounts (bank, with its branch and routing number, bKash, Nagad, Rocket or other). It is separate from **Staff Management**, which controls who can sign in, and from Attendance, which uses staff logins.

Starred fields are required. An Employee ID and an NID number can each belong to one person only. An NID number must have 10, 13 or 17 digits. The list is paged and searches name, Employee ID, contact number and NID number.

Photos, NID images and ID card images are stored privately in MinIO under `employee-images/`, with their details in `stored_files`, and open only through short-lived links. Permissions: `EMPLOYEE_VIEW` (includes NID and salary details), `EMPLOYEE_CREATE`, `EMPLOYEE_EDIT` and `EMPLOYEE_DELETE`. Deleting an employee is permanent, and the images go in the nightly orphan purge.

### Expense (Daily)

**Expense (Daily)** is where employees and moderators apply for what they spent, and an admin approves it. It is kept **separate from Expenses on purpose**: nothing here changes the expense totals, net profit or the dashboard.

- **Adding:** date, category, amount, details and an optional bill (photo or PDF). The date can't be in the future. Choosing **Other** opens a field for what it was for. Saving sends it for approval, and the person can take it back until it is decided. Admins approve but don't add expenses.
- **Approving:** the **Approvals** tab shows all the details. The approver enters **Paid** (up to the expense), **Due** is worked out, and they approve, or reject with a required reason. Nobody decides their own expense. A later payment can be recorded on an approved expense until nothing is due.
- **List:** paged, with filters and cards for total approved, paid, due and waiting for approval. The cards follow every filter except status, and money counts approved expenses only.
- **Editing and deleting:** whoever has the permission can edit or delete anyone else's expense, even one already decided. What was paid stays, so the amount can't drop below it. Nobody edits their own.
- **Categories** are managed from the page. One that has been used can't be deleted, only deactivated. **Other** is always offered.
- **Permissions:** `DAILY_EXPENSE_CREATE` (add and see your own), `DAILY_EXPENSE_VIEW` (see everyone's), `DAILY_EXPENSE_APPROVE`, `DAILY_EXPENSE_EDIT`, `DAILY_EXPENSE_DELETE` and `DAILY_EXPENSE_CATEGORIES`. Existing employees and moderators got `DAILY_EXPENSE_CREATE`, and it starts ticked for a new Employee.

### Expense (Boost)

**Expense (Boost)** tracks what is spent on boosting ads and the dollars bought to pay for it. It is kept **separate from Expenses on purpose**: nothing here changes the expense totals, net profit or the dashboard.

- **Add cost:** date, dollars and dollar rate, and the taka is worked out. The rate starts at the average buying rate and can be changed. The taka is saved with the entry, so later purchases never change past days.
- **Buy cost:** date and one or more parts, such as $5 for ৳500 and $6 for ৳600. **Calculate** shows the total and what each dollar cost, and only then can it be saved. Any change means calculating again.
- **Cards:** boost spent follows the dates chosen, as do dollars bought. Average per dollar and the dollar balance (bought minus spent) are always all-time, because dollars bought last month are still there to spend. The balance can go below zero when more was spent than was recorded as bought.
- **Editing:** both kinds of entry can be edited in the form they were added with. Changing a cost works out its taka again, and changing a purchase changes the average and the balance. Only that entry changes; other days keep the rate they were saved with.
- **Permissions:** `BOOST_VIEW`, `BOOST_COST_ADD`, `BOOST_BUY`, `BOOST_EDIT` and `BOOST_DELETE`. Purchases and the buying cards need `BOOST_BUY`, and editing or deleting a purchase needs it as well.

### Notifications

The **Notifications** menu shows what people did, and is also where an admin sets up everything about it. Nothing is fixed in the code.

- **Actions tab:** lists every action in the app, grouped by section. For each one, **On** decides whether it notifies, **Push** whether it also reaches phones, and **Moderator, Employee, Admin** whose actions count.
- **People tab:** for one person, ticks exactly which actions they **See** and which they get a **Push** for. Ticking anything lets them open the menu (`NOTIFICATION_VIEW`), and unticking everything removes it. With nothing set, admins get everything and nobody else gets anything, and an admin can be unticked too.
- **Firebase tab:** the connection. Nobody ever gets a notification about their own action.
- **Secrets:** the Firebase details are entered in the panel and stored in the database, with the private key encrypted using `COURIER_ENCRYPTION_KEY`. Nothing goes in the repository, Docker images or `.env`, and the private key is never sent back. The public web settings reach a browser only after sign-in.
- **No gaps:** endpoints that change data carry `@Notifies`, and `NotificationRecorder` handles them all from one place. `NotificationIntegrationTest.noEndpointThatChangesDataIsLeftOut` fails if a new one has neither that nor a place on its short list of exceptions.
- **Safety:** a notification is made only after the action succeeds, and a problem with it never fails the action. Descriptions leave out NID numbers, salary accounts and passwords, because they travel to phones. Notifications are deleted after 90 days.
- **Devices:** each person presses **Enable notifications** once on each device. Signing out stops pushes there; being signed out for inactivity doesn't. On iPhone (iOS 16.4 or newer) the panel must first be added to the Home Screen.

Sending uses FCM's HTTP API directly, with no Firebase library on the server.

### Attendance

Employees and moderators give attendance from their phones under **My Attendance**, when an admin has ticked *Check in and out* for them in Staff Management. A new Employee starts with it ticked. Admins never give attendance, even though they hold every permission.

- **Set up (Attendance → Settings):** give each person a check-in time, a check-out time, optional grace minutes and any days off in the week (one or several). Saving hours never grants the permission; Settings warns about anyone with hours who can't check in. Add any number of locations, each with a position and a radius. Shop and Warehouse start with no position, and a location without one can't be recognised.
- **Check in:** takes a live selfie (no gallery option), reads the phone's position and records the nearest location. Times come from the server in Bangladesh time, so the phone's clock has no effect. One check-in a day.
- **Photos:** the image is stored in MinIO under `selfies/`, its details in `stored_files`, and the record links to it. Lists show it through a presigned link. A record that is deleted leaves its photo to the nightly orphan purge.
- **Reasons:** being late (after check-in time + grace, counted from the check-in time), leaving before check-out time, or being outside every location's radius or having no position all need a reason, and the day then waits in **Approvals**.
- **Late fees** (`LATE_FEE`, *Add, change or remove late fees (office and remote)*): only admins, unless an admin ticks it for someone. *Approve late / early days* alone approves without touching the fee; the fee box is hidden and the server refuses any change. Nobody's own row shows the approve or late fee button.
- **Approval:** the admin sees the photo, reasons and location, and approves, with a late fee if they choose. An approved day leaves **Approvals** and stays in **Daily**, where **Late fee** changes or removes the fee at any time. Leaving early after an approved late arrival sends the day back for review and keeps the fee.
- **Staying late:** check-out works any time after the check-out time, and the time after it counts as **extra time**, shown on the day, on Monthly (and in Excel) and in a **Total extra time** card above the lists. It is shown only on the Attendance page, not on the employee's own page. Checking in early doesn't count as extra. Someone still checked in after midnight checks out on the day they checked in, until that day's hours start.
- **Days off** are never late or absent. Days before someone's shift was first set aren't counted. A day with a check-in and no check-out shows as **No check-out**; hours aren't guessed.
- **Corrections** (`ATTENDANCE_EDIT`) set a day's times by hand with a required note. Empty times clear the day. Nobody can approve or correct their own attendance.
- **Deleting** (`ATTENDANCE_DELETE`) permanently removes a day's record with its times, reasons and late fee, from the Daily list. The day can then be given again. Nobody can delete their own.
- **Monthly** shows one row per employee with totals, hours and late fees, and exports to Excel. Late fees are only recorded here; nothing is deducted automatically.
- **Filter and cards:** the Attendance page has an employee and month filter above two cards, Total working hours and Total late fee. With all employees selected, the cards also count people since removed from attendance, because their hours and fees still happened, and those people stay in the employee filter so their days can be corrected. Choosing one employee narrows the cards, Approvals and Monthly to them, and turns Daily into their month day by day. Hours count only days with both a check-in and a check-out.
- **Lists** are paged: 20 rows on Daily, Approvals and Monthly, 10 in Settings.

**Special hours** (Attendance → Settings) give different check-in and check-out times, or a day off, for one person or everyone, on a date, a date range or a weekday. The most specific wins: dates, then the weekly day off, then a weekday, then the normal shift, and someone's own setting beats one for everyone. So a date can call someone in on their day off, and a weekday setting can't. Lateness and early leaving use that day's hours, and days already given keep the hours they were saved with.

Shifts must end after they start on the same day, so overnight shifts aren't supported. A shift's times are copied onto each day's record, so changing a shift never rewrites past days.

#### Remote attendance

For people working from home: no camera and no location, just **Reply On** and **Reply Off** on My Attendance.

- **Office or Remote** is chosen per person in Attendance → Settings (needs *Manage shifts and locations*), and can be switched at any time. A remote worker can't check in at the office and is left out of the office lists; past office days stay. Their hours and days off are set in the same row and are optional: without hours, nothing is late, early or extra. Special hours apply to them too.
- **Permissions** (group *Remote attendance*): *Reply On and Off* (`REMOTE_MARK`, given to existing moderators by the migration), *View* (`REMOTE_VIEW`), *Approve late / early days* (`REMOTE_APPROVE`; late fees need *Add, change or remove late fees*), *Export remote attendance to Excel* (`REMOTE_EXPORT`) and *Add, edit and delete sessions* (`REMOTE_EDIT`). Admins hold all of them.
- **Reply On** takes an optional note and an optional image (stored in MinIO under `remote/`). Several On/Off sessions a day are allowed; only time On counts, so breaks don't. Pressing a button twice changes nothing.
- **Reply Off** offers **Break** (never asks for a reason) or **Done for today**. Done before the end time needs a reason.
- **Late:** the first Reply On of the day after start + grace needs a reason. Late or finished early sends the day to **Approvals**, where the admin approves with an optional late fee, and can later change or remove it. A break that never ends counts as finishing early once the hours are over.
- **Before and after the hours:** Reply On before the start and working past the end are both allowed. Time before the start and after the end counts as **extra time**, shown on the day, in an Extra time card, on each moderator's card and in Excel, all on the Attendance page only; the moderator's own page doesn't show it.
- **Forgot Reply Off:** every 5 minutes the server closes sessions still open at midnight, marks the day *Forgot Reply Off*, sends it to Approvals, and notifies. A closed-by-the-system session never counts as extra time; once the admin edits it to the real Reply Off time, it does.
- **Attendance → Remote** shows cards for hours, extra time, days worked, late days, finished early, forgot Reply Off and late fees (for everyone or one person), a card per remote worker with who is On right now, each day's sessions, approvals, and an Excel export. With *Add, edit and delete sessions*, the admin fixes times with a required note, or deletes a session or a whole day. Nobody changes or approves their own.

### Staying signed in

- **Admins** stay signed in until they press **Sign out**: no sign-out for inactivity, and closing the browser or restarting keeps the session. It renews on every use and only ends after **30 days without opening the panel** (`JWT_ADMIN_REFRESH_TTL`, default `30d`).
- **Moderators and employees** are signed out after **30 minutes** without using the panel (`JWT_REFRESH_TTL`), as before.
- **Sign out of all devices** (account menu) ends every session of the account at once, this device included; use it for a lost or shared phone or computer. Changing the password or deactivating the account does the same.

### Staff management

- Admins add staff (Employee, Moderator or Admin) with an initial password, tick each moderator's permissions, reset passwords, unlock locked accounts, and deactivate or reactivate accounts (`/api/staff`, admin-only).
- **Changes apply immediately.** Every API request checks that the account is still active and that its token was issued after the account's `sessions_valid_after` mark. That mark moves on deactivation, password reset, a self-service password change, and any role or permission change.
  - A deactivated user is rejected on their next request.
  - A moderator whose permissions changed is silently given a new token with the new permissions; they are not signed out.
- **Safety rules:** you can't deactivate yourself or remove your own admin role, and the last active admin can't be removed.
- Signing in updates last-login and lockout data with direct updates that leave the version unchanged, so a staff member signing in never makes an admin's open edit form "stale".

### Printing many invoices

Tick orders in the order list (or **Select all matching**) or in **Order to Print**, then **Print invoices**: one PDF opens in a new tab with every invoice, each starting on its own page and in the list's order, exactly as the single invoice (Urgent badge and picture pages included). Up to 100 at a time. Printing changes nothing on the orders and sends nothing to the courier. Permission: *Print the invoices of several orders at once* (`INVOICE_BULK_PRINT`), admins always; viewing orders alone isn't enough. `GET /api/orders/invoices.pdf?ids=…`.

### Order to Print

A work queue for printing products: **every order not yet shipped** (Placed, Accepted, Call confirmation, Hold, Processing), oldest first by default. An order leaves on its own when it is **Shipped** (or later) or **Cancelled**. Orders typed in Add Order, exchanges and orders sent by the Erezer shop all appear, with *Urgent*, *Exchange* and *Website* badges.

- **Each order** shows its number, status and date, then every product with its **pictures large**, its **name**, **size**, colour, quantity, product code and the picture's description. Click a picture to see it full screen: click again for its real size, ← → or the arrows for the order's other pictures, Esc to close.
- **View** (top right), like a file explorer: Extra large, Large, Medium or Small icons (each picture a tile), List, or Details (a table; cards on phones), plus **Columns**: Auto, 1, 2 or 3 orders side by side (phones always one). Both are remembered on each device.
- **Printed tick:** *Mark printed* records when and by whom; *Not printed* takes it back. The cards at the top (To ship, Not printed, Printed) also filter the list. The tick doesn't remove the order; shipping does.
- **Permissions:** *View orders to print* (`PRINT_QUEUE_VIEW`) shows the queue: products only, no prices and no customer, so someone who only prints sees nothing else. *Mark orders as printed* (`PRINT_QUEUE_MARK`) adds the tick and includes viewing. Admins have both. The order number opens the order only for people who can view orders.
- `GET /api/print-queue` (`q`, `printed`, `sort=oldest|newest`, `page`, `size`), `GET /api/print-queue/counts`, `PUT /api/print-queue/{id}/printed`.

### Sold Products

**Delivered sales by category.** The category is the **product name** on the order, grouped ignoring capitals and extra spaces and shown with its most common spelling. Product name in Add Order suggests names already used, so a category isn't typed three ways.

- **Filters:** delivery date (presets or custom), category and Order ID. **Export** produces an Excel file with a *By category* sheet and an *Orders* sheet.
- **By category:** orders, pieces, total sale, delivery charge and courier cost, plus a totals row. Click a category to see its orders.
- **Orders:** one row per order and category, showing Order ID, delivery date, category, pieces, sale, delivery charge and courier cost.
- **Rules:**
  - Only **delivered** sales count, the same rule as the dashboard. Returned orders and exchanges are left out, and pieces sent back from a partly returned order are taken off.
  - Sale = the items' price − their share of the discount, without the delivery charge.
  - The order's **discount, delivery charge and courier cost are shared by pieces**: 2 tees + 1 cap → the tees carry 2/3. The order's largest category takes the rounding leftover, so the shares add up to the order exactly.
  - Courier cost = the courier's real charge, or the delivery charge when unknown.
- **Permission:** *View sold products*.

### Reject Track

**Reject Track** records rejected pieces, with cards for the total, Solid Color, Printed and how many came from stock.

- **Add Reject:** the variant list is the same as in Add Order, plus **Other**. Then type (Solid Color or Printed), size, quantity, date and a note.
- **A stock variant** loses the pieces at that size, and it can't go below zero. The Stock history shows them as *Rejected*.
- **Other** opens a field for the name and never changes stock.
- **Editing or deleting** corrects a mistake, so what the reject took goes back into stock first (shown as *Reject removed*), then any edit takes what it now needs. An edit that stock can't cover changes nothing.
- **Permissions:** `REJECT_VIEW`, `REJECT_CREATE`, `REJECT_EDIT` and `REJECT_DELETE`.

### Stock

**Stock is counted per variant and size.** A variant is a colour or design the admin names (*Black*, *Navy Blue*); it comes in some of the admin's sizes, and each variant + size has its own count. The Stock menu is a grid: one row per variant, one column per size (— = it doesn't come in that size), and the total.
- **Sizes (admins only):** **Sizes** on the Stock page holds the one size list for the shop (S, M, L, XL, XXL to start). Add, rename, reorder (the order is used everywhere) and switch sizes off. A size that variants use can't be deleted, only switched off. Permission *Manage the size list* is admin-only.
- **Adding:** **Add Variant** takes a name and the pieces of each size (leave a size empty if the variant doesn't come in it). **Add Bulk Variant** is a table with a column per size. Nothing is saved if a name is repeated or already exists, ignoring case.
- **Updating:** **Update** renames a variant and sets each size's count, adds sizes, and takes sizes off (only once they're at 0), with an optional note. **Bulk Update** lists every size of the ticked variants: *Add*, *Remove* or *Set to*; nothing changes if any would drop below 0.
- **History:** every change, with the size, who made it and the linked order.
- **Low stock:** a card and a filter for sizes with 5 or fewer pieces (`app.stock.low-threshold`).
- **Before sizes existed:** each variant's count moved into a **No size** column, so nothing was lost and old orders still balance. Spread it with **Update** (lower *No size*, raise the sizes by the same number); an empty *No size* disappears. Variants named with the size in them (*Navy Blue - M*) can be moved with **Merge**: choose *Navy Blue* and size *M*, and its pieces and the orders holding them move across; the old variant is removed.

**Order form:** **Variant** replaces Color. Typing suggests every variant whose name contains the text. Once a variant is picked, **Size** becomes a list of its sizes with how many are left; out-of-stock sizes can't be picked, and a variant with a single size picks it by itself. The chosen size is written on the order (invoice, Steadfast note). Without a variant, Size stays free text and the item isn't tracked. Exchanges choose the replacement's variant and size the same way.

**Stock follows orders automatically:**

| Event | Stock |
|---|---|
| Order placed | taken |
| Quantity edited | moves by the difference |
| Order cancelled or deleted | given back |
| Returned (refused at the door or after delivery) | **no change**: add resellable pieces back yourself with Update |
| Exchange created | replacement taken |
| Exchange delivered | **no change**: the item the customer sent back isn't restocked by itself |
| Returned order later cancelled or deleted | **no change** for the returned pieces (pieces never sent back are freed as usual) |

An order needing more than is in stock is refused as a whole ("Only 3 of Black / M left").

**Implementation:** each order change re-checks how much stock of each variant + size the order should hold against what its history says it holds, and moves only the difference. Every quantity change is one guarded SQL update, so two orders can't both take the last piece. Orders placed before stock existed never move stock.

**Permissions:** *View stock* and *Add and update stock*. Order takers can search variants without either.

### Order source and image descriptions

Each order records who accepted it (the signed-in person by default, any active staff member can be chosen) and its platform: Facebook, Instagram, WhatsApp, TikTok, Website, Phone call, In the shop or Other. Choosing **Other** in either list opens a field to write it in. Both are required on new orders and optional when editing an older order that has none. Neither is printed on the invoice. The list of platforms lives in `OrderPlatform.java` and `order-labels.ts`.

The dashboard lists orders by person and by platform for the chosen period: the number of orders and their order totals. It counts sales orders by order date and leaves out cancelled orders and exchanges. A typed name or platform gets its own line, whatever its capitals. Older orders show as **Not set**.

Each product image can have a description of up to 500 characters, printed in bold under the image on the invoice. Up to about three lines fit in a normal slot, which keeps two rows on a page. A longer description makes the slot taller, and a slot that no longer fits moves to the next page.

### Order status, order date, notes and courier cost permissions

- **Flow:** Placed → Accepted → Call confirmation → Hold → Processing → Shipped → Out for delivery → Delivered, plus Cancelled and Returned. *Call confirmation* means the customer confirmed the order on the phone; like any step it can be skipped, and such orders can already be sent to the courier. *Hold* is for orders that must wait (e.g. for the customer or stock); a held order can't be sent to the courier until it moves on. *In production* is retired: its orders became Processing, and old timeline entries still show it.
- **Change status freely** (`ORDER_STATUS_OVERRIDE`; admins always): move an order to **any** status at any time, backwards and after Cancelled or Delivered.
  - The change is logged as "Status changed manually".
  - The delivered/returned/cancelled dates follow the new status, so the dashboard and Sold Products stay right. Moving back before delivery removes the sale; undoing a mistaken return keeps the original delivery date.
  - Stock follows too; reopening a cancelled order takes stock again, or is refused when there isn't enough.
  - Before overriding an order booked with Steadfast, the panel warns that Steadfast's own updates may change it again.
- **Without that permission,** staff with *Update order status* follow the normal forward flow.
- **Order and delivered dates** (`ORDER_DATE_EDIT`, *Choose or change the order and delivered dates*; admins always). Order date: an **Order date** calendar (date and time, Bangladesh time) in Add Order and Edit Order. It starts at today; pick any day, earlier or later (one click on a day, with Yesterday / Today / Tomorrow shortcuts and a time box). The order date is the date used everywhere: order list and filters, invoice, export, customers and the dashboard's placed orders. The timeline's *Placed* step moves with it, and a change on an existing order is noted on it ("Order date changed from … to …"). Without the permission the field isn't shown, and new orders are dated when saved.
  - **In the orders list:** click an order's date to change it right there. Tick orders and use **Change date** in the bar at the bottom to move them all to one day, either their **order date** or their **delivered date**, keeping each order's own time of day unless you set one. Orders that can't take it (e.g. not delivered yet) are skipped and listed. Ticking orders is offered to anyone with this permission or *Send orders to courier*.
  - **Entry time:** every order also keeps when it was actually entered, which changing the order date never touches. The list's **Sort** dropdown orders by order date (newest or oldest) or by **entry** (newest or oldest; entry order follows the order IDs, so it is exact for old orders too), and the Date column shows "Entered …" under an order whose date was moved away from it. Export follows the sort and has an *Entered* column. The invoice and the courier keep using the order date. Orders from before this existed got their entry time from the order date, or from the first "Order date changed from …" note when the date had been changed.
  - **One day and totals:** the Date filter has **Pick a day…** (a calendar with previous / next day arrows), and any date filter can read **By order date** or **By entry date**. Whenever any filter is set, a bar above the list shows how many orders match and their total, advance and due, for every matching order, not just the page (`GET /api/orders/totals`, same filters as the list). Cancelled orders are counted but left out of the amounts. Export and "select all matching" follow the same filters.
  - **Product discount:** each product line in Add / Edit Order has an optional **Discount**, as **%** (at most 100%) or **৳ flat** (at most the line itself). The line total is after it, so subtotal, total, due, the courier's collection, Sold Products and exchange or return credits all follow; the order's own Discount still applies on top. The invoice keeps the unit price and shows the discount in red under the product ("10% off · − ৳180.00"). The shop API accepts `discountType` (`PERCENT`/`FLAT`) and `discountValue` per item.
  - **Urgent delivery:** a switch in Add / Edit Order (Order details). Urgent orders get a red **Urgent** badge in the list and on the order page, a red **URGENT DELIVERY** badge on the invoice, and an *Urgent* column in the export. The list's **Delivery** filter shows urgent or not-urgent orders (`urgent=true|false`). It is not sent to the courier.
  - **Searching keeps your page:** on every list, typing a search starts at page 1, and clearing the search box goes back to the page you were on.
  - **Delivered date:** on a delivered order's page, **Change** next to "Delivered …" sets it by hand with the same calendar; the sale then counts on that day in the dashboard and Sold Products. It can't be before the order date; the timeline's *Delivered* step moves with it and the change is noted on the order.
- **Add internal notes** (`ORDER_NOTE_ADD`) and **Record the courier cost** (`ORDER_COURIER_COST`) are separate permissions. Both work on any order, at any time; the courier cost can be entered before shipping. When these were introduced, staff who had *Edit orders* or *Update order status* were given both, so nobody lost access.

### Advance and due

- **On an order:** an optional **Advance** is what the customer paid before delivery (e.g. by bKash). **Due** = total − advance. You can type either one; the other is filled in, and the advance can't exceed the total.
- **Steadfast:** on cash-on-delivery orders it collects only the **due**.
- **Invoice:** shows *Advance paid* and *Due*.
- **Orders list:** shows both under the total. The Payment dropdown filters by **Advance paid** or **Due** (something still to collect).
- **Excel export:** includes both columns.
- **Dashboard:** unchanged, because revenue is still booked at delivery for the full total.

### Courier cost (internal)

Every shipped order has a **Total courier cost** panel on its page. It's visible to staff only and never on the invoice.

- **Value used:** the courier's real charge. Steadfast fills it in automatically; staff can enter or correct it, e.g. for other couriers.
- **When unknown:** the delivery charge stands in, marked *estimate*.
- **Returns:**
  - Returned after delivery: the return charge is added.
  - Refused at the door: the courier's charge covers both ways; when unknown, it's delivery + return.
- **Dashboard card, Total Courier Cost:** everything paid to couriers in the period. That is the delivery cost of deliveries (exchanges included) plus the courier cost of returns, shown split into delivery and returns.

### Exchanges

An exchange swaps items of a **delivered** order. It is a new order of type *Exchange*, linked to the original. The original order, its invoice and its dashboard figures never change. The exchange goes through production, Send to Steadfast and tracking like any order.

- **Start:** the **Exchange** button beside **Add Order** (find the order by number or phone), or the button on a delivered order's page.
- **Time limit:** none. A delivered order can be exchanged at any time.
- **Items:** each item is **Exchange** or **Not included**. Partial quantities are allowed (1 of 2). A unit can be exchanged (or returned) only once; a cancelled exchange, or one refused at the door, frees its units again.
- **Replacement:** pre-filled with the original product, including its images, so a size change is one edit.
- **Money:**
  - **Credit** = what the customer paid for the returned items (the price, less its share of the original discount).
  - **Price difference** = new items − credit. A positive difference is collected. If the replacement is cheaper, the admin chooses **Refund** or **No refund** each time.
  - **Delivery paid by Customer / Erezer:** covers only the exchange delivery charge. The reason (Wrong size, Defective, …) suggests who pays.
  - **Rider collects (COD)** = the positive difference + the delivery charge if the customer pays.
- **Courier:** the Steadfast note always starts with "EXCHANGE - collect the old item(s): …".
- **Exchange invoice:** a separate PDF showing the new items, returned items and the summary.
- **Order ID:** optional, like Add Order; left empty, one is generated.
- **Editing:** an exchange order is edited like any order (items, sizes, prices, customer, delivery charge, advance). The money is worked out again: the rider collects the positive difference against the returned items' credit, plus the delivery if the customer pays it. Exchanges have no discount. An order with exchanges or returns keeps its products as they are (its customer, payment and delivery details can still be edited).
- **Dashboard:** booked on the exchange's delivery date.
  - **Total Exchange Items**, plus the items **paid by Customer** and **paid by Erezer**.
  - Product revenue grows only by the positive difference. Refunds on cheaper exchanges, and Erezer-paid delivery (the courier's real charge when known), reduce net profit.
- **Permission:** *Create exchanges*, which can be given to moderators.

### Returns

Every return is a **record** on the order (reason, return charge, **Paid by Customer / Erezer**, refund, items), shown as a *Return* card on the order page and editable afterwards. There is **no time limit**. **Returns don't change stock**: if the pieces can be sold again, add them back on the Stock page.

- **Return after delivery:** the **Return** button beside **Add Order** (find the order by number or phone), or the button on a delivered order's page.
  - Tick the products and how many pieces come back. Some products only → the order stays *Delivered* with a **Partly returned** badge; everything → it becomes *Returned*.
  - The **reason** suggests who pays; it stays editable.
  - **Refund** = the products' value (price less its share of the discount) − the return charge **if the customer pays it**. The delivery charge is not refunded.
- **Refused at the door:** mark the order **Returned** (or Steadfast does). When marking it by hand, the admin must choose **Return charge paid by** each time; there is no default. Steadfast's automatic updates record Erezer. If the customer pays, their share (delivery + return charge) is kept from any **advance** and the rest refunded.
- **Undoing:** moving a Returned order to another status cancels its return records; the card disappears.
- **Dashboard:** booked on the day the return is recorded. **Total Returned Items**, plus items **paid by Customer** and **paid by Erezer** with their charges. Erezer-paid charges are a cost; customer-paid charges on refused parcels are recovered and added back to net profit.
- **Permission:** *Create returns* (moderators can be given it). Correcting a return also works with *Update order status*.

### Customers

- There is no separate customer table: customers are aggregated from order details, **one per phone number**. A generated column `orders.customer_phone_key` (migration `V5`) strips formatting and the `880` country code, so `+880 1711-111111`, `8801711111111` and `01711 111111` are the same customer. Order search uses the same key.
- Name, email and address come from the customer's most recent order. **Total paid** = order totals of their delivered orders (incl. delivery charge); pending, cancelled and refused orders are not counted. Customers with a return rate of 50% or more are flagged.
- `GET /api/customers` (server-side paging, search, `segment=repeat|returns`, `sort`) needs **View customers**. `GET /api/customers/export.xlsx` needs the separate **Export customers** permission, because it takes personal data out of the system. Admins have both.

### Courier: Steadfast integration

**Setup (admin):** in **Courier Settings**:
1. Enter the API key and secret key from your Steadfast merchant panel. They are stored encrypted with `COURIER_ENCRYPTION_KEY`.
2. Click **Test connection**. It first calls `/ping` (no keys), so "Steadfast can't be reached" is told apart from "keys rejected", then shows your balance.
3. Turn on **Enabled**.
4. For instant status updates, paste the callback URL `https://<your-domain>/api/webhooks/steadfast` and a token into Steadfast's **Webhook** page. Either generate the token in the panel or paste one generated in Steadfast (letters, digits and `- _ . =`, 16-200 characters). This needs a public https domain. Without it, a background job re-checks parcels in transit every 10 minutes.
   - Every webhook must carry the token as `Authorization: Bearer` **and** a valid `X-Signature`: the hex HMAC-SHA256 of the raw body, keyed with the token. Both are compared in constant time, and the token is stored encrypted.
   - Parcel events (`delivery_status`, `tracking_update`) are applied. Account events (`payment_request`, `user_update` and the rest) get 200 "ignored", so Steadfast doesn't retry them.

**Sending** (permission **Send orders to courier**). Accepted, Call confirmation, In production and Processing orders can be sent:
- **One order:** the **Send to Steadfast** button on the order page opens a preview.
  - It shows recipient, normalised phone and address, and has editable COD (default: the **due**, total − advance; ৳0 only for a bKash, Nagad, bank or card order with no advance recorded, which counts as paid in full. A partly prepaid order still has the rest collected). The preview shows the total, the advance and the due, delivery type, item description and rider note.
  - It warns about every problem and about customers who returned parcels before.
  - **Check record** shows Steadfast's fraud check for the phone across all merchants: delivery and cancellation ratio, parcel counts, fraud reports. A ratio Steadfast can't compute is shown as "Unknown", never as 0%. The check runs on demand because Steadfast limits it per account; when the limit is used up, a 429 message appears and sending still works.
  - COD can have paisa (up to 2 decimals, ৳0-৳1,000,000). The characters `{ } ; < > $`, which Steadfast replaces with spaces, are removed in the preview, so it shows exactly what will be booked.
  - On success the order becomes **Shipped**, with Steadfast's tracking code.
- **Bulk:** tick orders on the Orders list (or "select all N matching" the current filters, up to 500), then **Send to Steadfast**.
  - The preview marks each order Ready / Needs fixing / Not eligible and lets you adjust COD.
  - Sending runs in the background, 4 orders at a time, each through the same safe path. A live progress view shows the per-order result, and failures can be reviewed and resent.

**Safety:**
- **No double booking:** one shipment per order is enforced by a unique index plus a row lock.
- **Unknown outcomes:** a timeout leaves the shipment "confirming"; it is resolved by looking up the invoice, never by resending.
- **Steadfast rejections** (4xx) release the order so it can be fixed.
- **Duplicate invoice:** if Steadfast already has a parcel with the order number (`THIS_INVOICE_ALREADY_EXISTS`), the existing parcel is linked to the order instead of being released or rebooked.
- **Lockout protection:** Steadfast locks an account for 60 minutes after 10 failed authentications in 5 minutes, even with the right keys afterwards. So a bulk send **stops at the first 401 or 429**: the remaining orders are marked "Not sent", with the reason. The poller also pauses until its next run on 401 or 429, and wrong keys are never retried.
- **Keys** never leave the server, and requests never follow redirects.

**Status sync** (webhook, poller or the **Refresh status** button):

| Steadfast status | Effect |
|---|---|
| `delivered` | Order → **Delivered** |
| `cancelled` | Order → **Returned** |
| `partial_delivered`, `hold`, `exceptional` (lost or damaged), `unknown` | Flagged "needs attention"; no automatic change. Releasing a `hold` needs Steadfast support |
| `in_review`, `pending` (with the courier, not yet attempted), `*_approval_pending` | Shown on the order only |

- Orders never move backwards.
- The courier's real charge is stored in `orders.courier_charge`, and the dashboard uses it:
  - a refused parcel costs exactly what Steadfast charged;
  - delivered orders add the difference between the delivery charge collected and the courier's charge.

**Checked against the official API guide** (base URL `https://portal.packzy.com/api/v1`, `Api-Key`/`Secret-Key` headers, field limits, statuses, webhook signing, fraud check). Steadfast has no sandbox, so before going live book **one real test parcel** and cancel it in the Steadfast panel. Bulk sending deliberately uses `create_order` once per parcel instead of `/create_order/bulk-order`. That keeps one safe path (reserve → book → confirm) with a per-order result. At 4 in parallel it stays far below the 6,000/min booking limit.

### Shop connection: orders from the Erezer shop

The Erezer shop (erezer.com) can send its website orders here. In the shop admin, staff tick one or more orders and choose **Send to Erezer Invoice**; nothing is sent automatically.

**Setup (admin):** **Shop Connection** in the menu (permission *Manage the Erezer shop connection and its key*, admin-only).
1. **Make a key.** It is shown once; only its SHA-256 and last characters are stored. Making a new key stops the old one at once; **Disconnect** removes it.
2. Paste the key and this panel's address into the shop admin's **Settings**.

**What arrives** (`POST /api/integrations/shop/orders`, key in `X-Shop-Key`, one order per request):
- `multipart/form-data`: the order as JSON in the part `order`, and each product line's photos as files named `item-0`, `item-1`… (in the order of `items`).
- The order keeps the shop's number (EZ-…). Order numbers are unique here, so sending an order again answers **EXISTS** with the first one and changes nothing.
- Platform **Website**, taken by **Erezer website** (an inactive account that can't sign in; shop orders and their photos are recorded under it). The order date is when the customer ordered.
- Payment: cash on delivery arrives as Cash; a paid bKash order as bKash with the paid amount as **Advance**, so nothing is due.
- Products are plain items (not stock variants), so **stock doesn't move**. Colour, fit and size are on the item, and printed under each photo on the invoice.
- **Photos** are stored like ones uploaded in Add Order (JPEG/PNG/WebP, up to 10 MB, 10 per line). A file that can't be kept is left out and counted in `missingPhotos`; it never stops the order.
- The answer is `CREATED` (201), `EXISTS` or `FAILED` with the reason (e.g. an advance larger than the total); a wrong or missing key is 401 `SHOP_KEY_INVALID`.

### Object storage

The backend talks to MinIO through the AWS S3 SDK, so any S3-compatible store works by changing `STORAGE_*`.

> ⚠ MinIO stopped publishing free Docker images in late 2025. `minio/minio:latest` works here because this machine has it cached (RELEASE.2025-09-07). Before deploying to a new server, do one of the following and set `MINIO_IMAGE`:
> - push that image to your own registry;
> - build MinIO from source;
> - switch to another S3-compatible store (Garage, SeaweedFS).

## Production

Live at **https://erezer.site**, on the same Hostinger VPS as the Erezer shop. Push to `main` and GitHub Actions tests, builds and deploys, rolling back on failure. The shop's Caddy serves the panel with automatic https.

**[DEPLOYMENT.md](DEPLOYMENT.md)** has the full setup (DNS, VPS, GitHub secrets), plus day-to-day operation, backups and troubleshooting.

| File | Role |
|---|---|
| `compose.prod.yaml` | Production overlay: no host ports, joins the shared `erezer-edge` network, memory caps, nightly backups |
| `compose.deploy.yaml` | Runs the Docker Hub images CI built, instead of building on the VPS |
| `deploy/deploy.sh` | Runs on the VPS: pull, start, health gate, rollback, Caddy site update |
| `deploy/caddy/erezer-invoice.caddy.template` | The `erezer.site` site block for the shop's Caddy |
| `.github/workflows/cd.yml` | Push to `main` → test → build → deploy → smoke test |
| `.env.prod.example` | Template for the VPS's private `.env` |
