import { NgTemplateOutlet } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, DestroyRef, inject, linkedSignal, signal } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { AuthService } from '../../core/auth/auth.service';
import { errorMessage } from '../../core/http/api-error';
import { ToastService } from '../../core/notify/toast.service';
import { SearchPage } from '../../shared/search-page';
import { BdDatePipe } from '../../shared/ui/bd-date.pipe';
import { Pagination } from '../../shared/ui/pagination';
import { BulkInvoices, MAX_BULK_INVOICES } from '../orders/data/bulk-invoices';
import { StatusBadge } from '../orders/status-badge';
import { ImageViewer, ViewerImage } from './image-viewer';
import { PrintImage, PrintItem, PrintOrder, PrintQueueApi, PrintQuery } from './print-queue.api';

const DEBOUNCE_MS = 300;
const VIEW_KEY = 'erezer.printQueue.view';

/** Like a file explorer: four picture sizes, a list, and a table. */
type View = 'xl' | 'large' | 'medium' | 'small' | 'list' | 'details';

interface ViewOption {
  value: View;
  label: string;
  icon: string;
  /** Orders per page: smaller pictures fit more. */
  pageSize: number;
  /** Tile width for picture views; phones get fewer, wider columns. */
  tile?: string;
}

const VIEWS: readonly ViewOption[] = [
  { value: 'xl', label: 'Extra large icons', icon: 'fa-image', pageSize: 10, tile: 'min(320px, 100%)' },
  { value: 'large', label: 'Large icons', icon: 'fa-table-cells-large', pageSize: 10, tile: 'min(220px, calc(50% - 6px))' },
  { value: 'medium', label: 'Medium icons', icon: 'fa-table-cells', pageSize: 20, tile: 'min(150px, calc(33.3% - 8px))' },
  { value: 'small', label: 'Small icons', icon: 'fa-grip', pageSize: 30, tile: 'min(100px, calc(25% - 9px))' },
  { value: 'list', label: 'List', icon: 'fa-list', pageSize: 30 },
  { value: 'details', label: 'Details', icon: 'fa-table-list', pageSize: 30 },
];

const COLUMNS_KEY = 'erezer.printQueue.columns';

type Columns = 'auto' | '1' | '2' | '3';

/** How many orders sit side by side. Auto depends on the view (see {@link AUTO_COMPACT}); phones always show one. */
const COLUMN_OPTIONS: readonly { value: Columns; label: string; title: string; css: string }[] = [
  {
    value: 'auto',
    label: 'Auto',
    title: 'Fits the view: three for small pictures and lists, two for large pictures, one on phones',
    css: 'grid grid-cols-1 items-start gap-4 xl:grid-cols-2',
  },
  { value: '1', label: '1', title: 'One order per row', css: 'grid grid-cols-1 items-start gap-4' },
  { value: '2', label: '2', title: 'Two orders side by side', css: 'grid grid-cols-1 items-start gap-4 md:grid-cols-2' },
  { value: '3', label: '3', title: 'Three orders side by side', css: 'grid grid-cols-1 items-start gap-4 md:grid-cols-2 xl:grid-cols-3' },
];

/** Auto with small pictures or a list: their orders are short, so three fit side by side on a wide screen. */
const AUTO_COMPACT = 'grid grid-cols-1 items-start gap-4 md:grid-cols-2 2xl:grid-cols-3';

/** One picture of a product: what a tile shows. A product without pictures still gets a tile. */
interface Tile {
  item: PrintItem;
  image?: PrintImage;
  index: number;
}

/**
 * Orders waiting to be printed: everything not yet shipped, oldest first, with each product's pictures.
 * The View menu shows them like a file explorer: pictures from extra large to small, a list, or a table.
 * An order leaves when it is shipped or cancelled; the "Printed" tick marks the printing as done before that.
 */
@Component({
  selector: 'app-print-queue-page',
  imports: [BdDatePipe, ImageViewer, NgTemplateOutlet, Pagination, RouterLink, StatusBadge],
  host: { '(document:click)': 'viewMenuOpen.set(false)' },
  template: `
    <h1 class="page-title">Order to Print</h1>
    <p class="page-subtitle">Orders not yet shipped, with their products to print. An order leaves this list once it is shipped.</p>

    <div class="mt-6 grid grid-cols-3 gap-3">
      <button type="button" class="card p-3 text-left transition hover:border-brand/60 sm:p-4" [class.border-brand]="printed() === ''" (click)="setPrinted('')">
        <p class="text-xs text-slate-400">To ship</p><p class="mt-1 text-xl font-bold text-white sm:text-2xl">{{ counts()?.total ?? 0 }}</p>
      </button>
      <button type="button" class="card p-3 text-left transition hover:border-brand/60 sm:p-4" [class.border-brand]="printed() === 'false'" (click)="setPrinted('false')">
        <p class="text-xs text-slate-400">Not printed</p><p class="mt-1 text-xl font-bold text-amber-300 sm:text-2xl">{{ counts()?.notPrinted ?? 0 }}</p>
      </button>
      <button type="button" class="card p-3 text-left transition hover:border-brand/60 sm:p-4" [class.border-brand]="printed() === 'true'" (click)="setPrinted('true')">
        <p class="text-xs text-slate-400">Printed</p><p class="mt-1 text-xl font-bold text-emerald-300 sm:text-2xl">{{ counts()?.printed ?? 0 }}</p>
      </button>
    </div>

    <div class="mt-4 flex flex-wrap items-center gap-2">
      <input type="search" class="field w-full sm:w-72" placeholder="Search order number, product code…" [value]="search()"
             (input)="debounced($any($event.target).value)" aria-label="Search" />
      <select class="field w-auto" [value]="printed()" (change)="setPrinted($any($event.target).value)" aria-label="Printed">
        <option value="">All</option>
        <option value="false">Not printed</option>
        <option value="true">Printed</option>
      </select>
      <select class="field w-auto" [value]="sort()" (change)="sort.set($any($event.target).value)" aria-label="Order">
        <option value="oldest">Oldest first</option>
        <option value="newest">Newest first</option>
      </select>

      <!-- View menu, like a file explorer's -->
      <div class="relative sm:ml-auto">
        <button type="button" class="btn-secondary" (click)="$event.stopPropagation(); viewMenuOpen.set(!viewMenuOpen())"
                aria-haspopup="menu" [attr.aria-expanded]="viewMenuOpen()">
          <i class="fas" [class]="currentView().icon"></i> View <i class="fas fa-chevron-down text-xs"></i>
        </button>
        @if (viewMenuOpen()) {
          <div class="absolute right-0 z-30 mt-1 w-56 overflow-hidden rounded-lg border border-line bg-panel py-1 shadow-2xl sm:left-auto" role="menu" (click)="$event.stopPropagation()">
            @for (v of views; track v.value) {
              <button type="button" role="menuitemradio" [attr.aria-checked]="view() === v.value"
                      class="flex w-full items-center gap-3 px-3 py-2 text-left text-sm hover:bg-white/10"
                      [class]="view() === v.value ? 'bg-brand/15 text-white' : 'text-slate-300'" (click)="setView(v.value)">
                <span class="w-3 text-brand-light">@if (view() === v.value) { <i class="fas fa-circle text-[6px]"></i> }</span>
                <i class="fas w-4 text-center" [class]="v.icon"></i>
                {{ v.label }}
              </button>
              @if (v.value === 'small') { <div class="my-1 border-t border-line"></div> }
            }
            @if (view() !== 'details') {
              <div class="my-1 border-t border-line"></div>
              <p class="px-3 pb-1 pt-1 text-[11px] uppercase tracking-wider text-slate-500">Columns</p>
              <div class="flex gap-1 px-3 pb-2" role="radiogroup" aria-label="Columns">
                @for (c of columnOptions; track c.value) {
                  <button type="button" role="radio" [attr.aria-checked]="columns() === c.value" [title]="c.title"
                          class="flex-1 rounded border px-2 py-1 text-sm"
                          [class]="columns() === c.value ? 'border-brand bg-brand/20 text-white' : 'border-line text-slate-300 hover:bg-white/10'"
                          (click)="setColumns(c.value)">{{ c.label }}</button>
                }
              </div>
            }
          </div>
        }
      </div>
    </div>

    @if (canBulkPrint && rows().length > 0 && view() !== 'details') {
      <label class="mt-4 flex w-fit cursor-pointer items-center gap-2 text-sm text-slate-300">
        <input type="checkbox" class="h-4 w-4 accent-blue-600" [checked]="allOnPageSelected()" (change)="selectPage($any($event.target).checked)" />
        Select every order on this page
      </label>
    }

    <div class="mt-4 space-y-4">
      @if (rows().length === 0) {
        <p class="card p-10 text-center text-slate-500">
          @if (orders.isLoading()) { Loading… } @else { Nothing to print. }
        </p>
      } @else {
        @switch (view()) {
          @case ('details') {
            <div class="card overflow-hidden">
              <div class="overflow-x-auto">
                <table class="phone-cards w-full text-left text-sm">
                  <thead class="bg-app/60 text-xs uppercase tracking-wider text-slate-400">
                    <tr>
                      @if (canBulkPrint) {
                        <th class="w-10 px-3 py-3"><input type="checkbox" class="h-4 w-4 accent-blue-600" [checked]="allOnPageSelected()"
                          (change)="selectPage($any($event.target).checked)" aria-label="Select every order on this page" /></th>
                      }
                      <th class="px-3 py-3">Order</th>
                      <th class="px-3 py-3">Picture</th>
                      <th class="px-3 py-3">Product</th>
                      <th class="px-3 py-3">Size</th>
                      <th class="px-3 py-3">Colour</th>
                      <th class="px-3 py-3 text-right">Qty</th>
                      <th class="px-3 py-3">Status</th>
                      <th class="px-3 py-3">Printed</th>
                    </tr>
                  </thead>
                  <tbody class="divide-y divide-line">
                    @for (o of rows(); track o.id) {
                      @for (item of o.items; track $index; let first = $first) {
                        <tr [class.bg-red-500/5]="o.urgent" [class.border-t-2]="first && !$first">
                          @if (canBulkPrint) {
                            <td class="px-3 py-2">
                              @if (first) {
                                <input type="checkbox" class="h-4 w-4 accent-blue-600" [checked]="selected().has(o.id)"
                                       (change)="toggle(o.id, $any($event.target).checked)" [attr.aria-label]="'Select ' + o.orderNumber" />
                              }
                            </td>
                          }
                          <td class="px-3 py-2" data-label="Order">
                            @if (first) {
                              <ng-container *ngTemplateOutlet="orderNumber; context: { $implicit: o }" />
                              <span class="block text-xs text-slate-500">{{ o.orderedAt | bdDate: 'd MMM, h:mm a' }}</span>
                            }
                          </td>
                          <td class="px-3 py-2" data-label="Picture">
                            <div class="flex gap-1">
                              @for (img of item.images.slice(0, 3); track $index; let i = $index) {
                                <button type="button" class="h-12 w-12 shrink-0 overflow-hidden rounded bg-white/5" (click)="open(o, item, i)"
                                        [attr.aria-label]="'Open picture of ' + item.productName">
                                  <img [src]="img.url" alt="" loading="lazy" class="h-full w-full object-contain" />
                                </button>
                              } @empty { <span class="text-xs text-slate-500">–</span> }
                              @if (item.images.length > 3) { <span class="self-center text-xs text-slate-400">+{{ item.images.length - 3 }}</span> }
                            </div>
                          </td>
                          <td class="px-3 py-2 font-medium text-white" data-label="Product">{{ item.productName }}</td>
                          <td class="px-3 py-2" data-label="Size">@if (item.size) { <span class="rounded bg-white/10 px-2 py-0.5 font-semibold text-white">{{ item.size }}</span> } @else { – }</td>
                          <td class="px-3 py-2 text-slate-300" data-label="Colour">{{ item.color || '–' }}</td>
                          <td class="px-3 py-2 text-right text-white" data-label="Qty">{{ item.quantity }}</td>
                          <td class="px-3 py-2" data-label="Status">@if (first) { <app-status-badge [status]="o.status" /> }</td>
                          <td class="px-3 py-2" data-label="Printed">
                            @if (first) { <ng-container *ngTemplateOutlet="printedControl; context: { $implicit: o, compact: true }" /> }
                          </td>
                        </tr>
                      }
                    }
                  </tbody>
                </table>
              </div>
            </div>
          }
          @case ('list') {
            <div [class]="columnsClass()">
            @for (o of rows(); track o.id) {
              <article class="card min-w-0 overflow-hidden" [class.border-red-500/60]="o.urgent">
                <ng-container *ngTemplateOutlet="orderHeader; context: { $implicit: o, compact: true }" />
                <ul class="divide-y divide-line/60">
                  @for (item of o.items; track $index) {
                    <li class="flex items-center gap-3 px-3 py-2 sm:px-4">
                      @if (item.images.length) {
                        <button type="button" class="relative h-14 w-14 shrink-0 overflow-hidden rounded bg-white/5" (click)="open(o, item, 0)"
                                [attr.aria-label]="'Open pictures of ' + item.productName">
                          <img [src]="item.images[0].url" alt="" loading="lazy" class="h-full w-full object-contain" />
                          @if (item.images.length > 1) {
                            <span class="absolute bottom-0 right-0 rounded-tl bg-black/70 px-1 text-[10px] text-white">+{{ item.images.length - 1 }}</span>
                          }
                        </button>
                      } @else {
                        <span class="flex h-14 w-14 shrink-0 items-center justify-center rounded bg-white/5 text-slate-500"><i class="fas fa-image"></i></span>
                      }
                      <div class="min-w-0 flex-1">
                        <p class="truncate font-medium text-white">{{ item.productName }}</p>
                        <p class="truncate text-xs text-slate-400">{{ item.color }}{{ item.color && item.productCode ? ' · ' : '' }}{{ item.productCode }}</p>
                      </div>
                      @if (item.size) { <span class="shrink-0 rounded bg-white/10 px-2 py-0.5 text-sm font-semibold text-white">{{ item.size }}</span> }
                      <span class="shrink-0 text-sm text-slate-300">×{{ item.quantity }}</span>
                    </li>
                  }
                </ul>
              </article>
            }
            </div>
          }
          @default {
            <div [class]="columnsClass()">
            @for (o of rows(); track o.id) {
              <article class="card min-w-0 overflow-hidden" [class.border-red-500/60]="o.urgent">
                <ng-container *ngTemplateOutlet="orderHeader; context: { $implicit: o, compact: view() === 'small' || view() === 'medium' }" />
                <div class="grid gap-3 p-3 sm:p-4" [style.grid-template-columns]="'repeat(auto-fill, minmax(' + currentView().tile + ', 1fr))'">
                  @for (t of tilesOf(o); track $index) {
                    <figure class="flex min-w-0 flex-col rounded-lg border border-line p-1.5 transition hover:border-brand/60" [title]="tileTitle(t)">
                      @if (t.image) {
                        <button type="button" class="group relative block aspect-square w-full overflow-hidden rounded-md bg-white/5"
                                (click)="open(o, t.item, t.index)" [attr.aria-label]="'Open picture of ' + t.item.productName">
                          <img [src]="t.image.url" [alt]="t.item.productName" loading="lazy" class="h-full w-full object-contain transition group-hover:scale-[1.03]" />
                          <span class="absolute right-1 top-1 rounded bg-black/60 px-1.5 py-0.5 text-[10px] text-white opacity-0 group-hover:opacity-100"><i class="fas fa-search-plus"></i></span>
                        </button>
                      } @else {
                        <div class="flex aspect-square w-full items-center justify-center rounded-md bg-white/5 text-slate-500"><i class="fas fa-image text-2xl"></i></div>
                      }
                      <figcaption class="mt-1.5 min-w-0 px-0.5">
                        @if (view() !== 'small') {
                          <p class="truncate font-semibold text-white" [class.text-sm]="view() === 'medium'">{{ t.item.productName }}</p>
                        }
                        <div class="mt-0.5 flex flex-wrap items-center gap-1 text-xs">
                          @if (t.item.size) { <span class="rounded bg-white/10 px-1.5 py-0.5 font-bold text-white">{{ t.item.size }}</span> }
                          <span class="text-slate-400">×{{ t.item.quantity }}</span>
                          @if (t.item.color && view() !== 'small') { <span class="truncate text-slate-400">{{ t.item.color }}</span> }
                        </div>
                        @if (t.image?.description && (view() === 'xl' || view() === 'large')) {
                          <p class="mt-1 line-clamp-2 text-xs font-semibold text-amber-200">{{ t.image?.description }}</p>
                        }
                      </figcaption>
                    </figure>
                  }
                </div>
              </article>
            }
            </div>
          }
        }
      }
      @if (result(); as r) {
        @if (r.totalElements > 0) {
          <app-pagination [page]="r.page" [size]="r.size" [totalElements]="r.totalElements" [totalPages]="r.totalPages" (pageChange)="page.set($event)" />
        }
      }
    </div>

    <!-- An order's number: a link for people who can open orders. -->
    <ng-template #orderNumber let-o>
      @if (canOpenOrders) {
        <a [routerLink]="['/orders', o.id]" class="font-mono font-bold text-white hover:underline">{{ o.orderNumber }}</a>
      } @else {
        <span class="font-mono font-bold text-white">{{ o.orderNumber }}</span>
      }
      @if (o.urgent) { <span class="ml-1 rounded border border-red-500/60 bg-red-500/15 px-1.5 py-0.5 text-[10px] font-bold uppercase text-red-300"><i class="fas fa-bolt"></i> Urgent</span> }
      @if (o.orderType === 'EXCHANGE') { <span class="ml-1 rounded border border-brand/50 bg-brand/10 px-1.5 py-0.5 text-[10px] font-semibold uppercase text-brand-light">Exchange</span> }
      @if (o.platform === 'WEBSITE') { <span class="ml-1 rounded border border-sky-500/50 bg-sky-500/10 px-1.5 py-0.5 text-[10px] font-semibold uppercase text-sky-300">Website</span> }
    </ng-template>

    <!-- The printed tick, or who printed it. -->
    <ng-template #printedControl let-o let-compact="compact">
      <div class="flex flex-wrap items-center gap-2">
        @if (o.printedAt) {
          <span class="text-xs text-emerald-300"><i class="fas fa-check-circle mr-1"></i>{{ o.printedAt | bdDate: 'd MMM, h:mm a' }}{{ o.printedBy && !compact ? ' by ' + o.printedBy : '' }}</span>
        }
        @if (canMark) {
          <button type="button" [class]="(o.printedAt ? 'btn-secondary' : 'btn-primary') + (compact ? ' px-2 py-1 text-xs' : '')" [disabled]="saving() === o.id" (click)="togglePrinted(o)">
            <i class="fas" [class.fa-check]="!o.printedAt" [class.fa-undo]="!!o.printedAt"></i> {{ o.printedAt ? 'Not printed' : 'Mark printed' }}
          </button>
        }
      </div>
    </ng-template>

    <!-- The bar above each order's pictures. -->
    <ng-template #orderHeader let-o let-compact="compact">
      <header class="flex flex-wrap items-center gap-x-3 gap-y-2 border-b border-line" [class]="compact ? 'px-3 py-2' : 'px-4 py-3'">
        @if (canBulkPrint) {
          <input type="checkbox" class="h-5 w-5 cursor-pointer accent-blue-600" [checked]="selected().has(o.id)"
                 (change)="toggle(o.id, $any($event.target).checked)" [attr.aria-label]="'Select ' + o.orderNumber" />
        }
        <span [class.text-lg]="!compact"><ng-container *ngTemplateOutlet="orderNumber; context: { $implicit: o }" /></span>
        <app-status-badge [status]="o.status" />
        <span class="text-xs text-slate-400 sm:text-sm">{{ o.orderedAt | bdDate: 'd MMM y, h:mm a' }}</span>
        <div class="ml-auto"><ng-container *ngTemplateOutlet="printedControl; context: { $implicit: o, compact: compact }" /></div>
      </header>
    </ng-template>

    @if (canBulkPrint && selected().size > 0) {
      <div class="fixed inset-x-0 bottom-0 z-20 border-t border-line bg-panel/95 px-4 py-3 backdrop-blur lg:left-64" role="region" aria-label="Print invoices">
        <div class="flex flex-wrap items-center justify-between gap-3">
          <p class="text-sm text-slate-200"><span class="font-semibold text-white">{{ selected().size }}</span> order{{ selected().size === 1 ? '' : 's' }} selected</p>
          <div class="flex gap-2">
            <button type="button" class="btn-secondary" (click)="selected.set(empty)">Clear</button>
            <button type="button" class="btn-primary" (click)="printSelected()" [disabled]="printingMany() || selected().size > maxInvoices">
              <i class="fas" [class.fa-print]="!printingMany()" [class.fa-circle-notch]="printingMany()" [class.fa-spin]="printingMany()"></i>
              Print invoices{{ selected().size > maxInvoices ? ' (max ' + maxInvoices + ')' : '' }}
            </button>
          </div>
        </div>
      </div>
    }

    @if (viewer(); as v) {
      <app-image-viewer [images]="v.images" [(index)]="v.index" (closed)="viewer.set(null)" />
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class PrintQueuePage {
  private readonly api = inject(PrintQueueApi);
  private readonly toast = inject(ToastService);
  private readonly auth = inject(AuthService);

  protected readonly canMark = this.auth.hasPermission('PRINT_QUEUE_MARK');
  protected readonly canOpenOrders = this.auth.hasPermission('ORDER_VIEW');
  protected readonly canBulkPrint = this.auth.hasPermission('INVOICE_BULK_PRINT');
  protected readonly maxInvoices = MAX_BULK_INVOICES;
  protected readonly empty: ReadonlySet<number> = new Set();
  /** Orders ticked for printing their invoices; kept while moving between pages. */
  protected readonly selected = signal<ReadonlySet<number>>(this.empty);
  protected readonly printingMany = signal(false);
  private readonly bulkInvoices = inject(BulkInvoices);

  protected readonly views = VIEWS;
  /** Remembered on this device, like a folder's view. */
  protected readonly view = signal<View>(savedView());
  protected readonly viewMenuOpen = signal(false);
  protected readonly columnOptions = COLUMN_OPTIONS;
  /** Orders side by side; phones always show one column. */
  protected readonly columns = signal<Columns>(savedColumns());
  protected readonly columnsClass = computed(() => {
    const compact = this.view() === 'small' || this.view() === 'medium' || this.view() === 'list';
    if (this.columns() === 'auto' && compact) return AUTO_COMPACT;
    return COLUMN_OPTIONS.find((c) => c.value === this.columns())?.css ?? COLUMN_OPTIONS[0].css;
  });
  protected readonly currentView = computed(() => VIEWS.find((v) => v.value === this.view()) ?? VIEWS[1]);

  protected readonly search = signal('');
  protected readonly printed = signal<PrintQuery['printed']>('');
  protected readonly sort = signal<PrintQuery['sort']>('oldest');
  protected readonly page = linkedSignal({
    source: () => [this.printed(), this.sort(), this.search(), this.currentView().pageSize],
    computation: () => 0,
  });
  protected readonly saving = signal<number | null>(null);
  protected readonly viewer = signal<{ images: ViewerImage[]; index: number } | null>(null);
  private readonly searchPage = new SearchPage();
  private timer: ReturnType<typeof setTimeout> | undefined;

  protected readonly orders = rxResource({
    params: (): PrintQuery => ({
      q: this.search(),
      printed: this.printed(),
      sort: this.sort(),
      page: this.page(),
      size: this.currentView().pageSize,
    }),
    stream: ({ params }) => this.api.list(params),
  });
  private readonly countsData = rxResource({ params: () => this.search(), stream: ({ params }) => this.api.counts(params) });

  protected readonly result = computed(() => (this.orders.hasValue() ? this.orders.value() : undefined));
  protected readonly rows = computed(() => this.result()?.content ?? []);
  protected readonly counts = computed(() => (this.countsData.hasValue() ? this.countsData.value() : undefined));

  constructor() {
    inject(DestroyRef).onDestroy(() => clearTimeout(this.timer));
  }

  protected setColumns(value: Columns): void {
    this.columns.set(value);
    try {
      localStorage.setItem(COLUMNS_KEY, value);
    } catch {
      // Storage may be blocked; the change still applies for now.
    }
  }

  protected setView(value: View): void {
    this.view.set(value);
    this.viewMenuOpen.set(false);
    try {
      localStorage.setItem(VIEW_KEY, value);
    } catch {
      // Private windows may refuse storage; the view still changes for now.
    }
  }

  /** Every picture of the order as its own tile, like files in a folder. */
  protected tilesOf(order: PrintOrder): Tile[] {
    return order.items.flatMap((item) =>
      item.images.length ? item.images.map((image, index) => ({ item, image, index })) : [{ item, index: 0 }],
    );
  }

  /** Shown on hover: everything about the tile, for the small views that hide some of it. */
  protected tileTitle(t: Tile): string {
    return [t.item.productName, t.item.size ? `Size ${t.item.size}` : '', t.item.color ?? '', `Qty ${t.item.quantity}`, t.image?.description ?? '']
      .filter(Boolean)
      .join(' · ');
  }

  protected debounced(value: string): void {
    clearTimeout(this.timer);
    this.timer = setTimeout(() => {
      const q = value.trim();
      const page = this.searchPage.pageFor(this.search(), q, this.page());
      this.search.set(q);
      this.page.set(page);
    }, DEBOUNCE_MS);
  }

  protected readonly allOnPageSelected = computed(() => {
    const rows = this.rows();
    return rows.length > 0 && rows.every((o) => this.selected().has(o.id));
  });

  protected toggle(id: number, checked: boolean): void {
    const next = new Set(this.selected());
    if (checked) next.add(id);
    else next.delete(id);
    this.selected.set(next);
  }

  protected selectPage(checked: boolean): void {
    const next = new Set(this.selected());
    for (const o of this.rows()) {
      if (checked) next.add(o.id);
      else next.delete(o.id);
    }
    this.selected.set(next);
  }

  /** The ticked orders' invoices in one PDF, in the list's order. */
  protected async printSelected(): Promise<void> {
    const onPage = this.rows().map((o) => o.id).filter((id) => this.selected().has(id));
    const others = [...this.selected()].filter((id) => !onPage.includes(id));
    this.printingMany.set(true);
    await this.bulkInvoices.open([...onPage, ...others]);
    this.printingMany.set(false);
  }

  protected setPrinted(value: PrintQuery['printed']): void {
    this.printed.set(value);
  }

  /** Opens the order's pictures, starting at the one clicked. */
  protected open(order: PrintOrder, item: PrintItem, index: number): void {
    const images: ViewerImage[] = [];
    let start = 0;
    for (const it of order.items) {
      it.images.forEach((img, i) => {
        if (it === item && i === index) start = images.length;
        const parts = [it.productName, it.size ? `Size ${it.size}` : '', it.color ?? '', img.description ?? ''].filter(Boolean);
        images.push({ url: img.url, caption: `${order.orderNumber} · ${parts.join(' · ')}` });
      });
    }
    if (images.length) {
      this.viewer.set({ images, index: start });
    }
  }

  protected togglePrinted(order: PrintOrder): void {
    this.saving.set(order.id);
    this.api.markPrinted(order.id, !order.printedAt).subscribe({
      next: () => {
        this.toast.success(order.printedAt ? `${order.orderNumber} marked not printed` : `${order.orderNumber} marked printed`);
        this.saving.set(null);
        this.orders.reload();
        this.countsData.reload();
      },
      error: (err: unknown) => {
        this.toast.error(errorMessage(err));
        this.saving.set(null);
      },
    });
  }
}

function savedView(): View {
  try {
    const saved = localStorage.getItem(VIEW_KEY);
    if (VIEWS.some((v) => v.value === saved)) return saved as View;
  } catch {
    // Storage may be blocked; fall back to the default.
  }
  return 'large';
}

function savedColumns(): Columns {
  try {
    const saved = localStorage.getItem(COLUMNS_KEY);
    if (COLUMN_OPTIONS.some((c) => c.value === saved)) return saved as Columns;
  } catch {
    // Storage may be blocked; fall back to the default.
  }
  return 'auto';
}
