import { Component, computed, inject, signal } from "@angular/core";
import { DatePipe } from "@angular/common";
import { RouterLink } from "@angular/router";
import { finalize } from "rxjs";
import {
  apiError,
  Report,
  ReportService,
  statusLabel,
} from "../core/report.service";
import { AuthService } from "../core/auth.service";
import { ObjectivesComponent } from "./objectives.component";
@Component({
  selector: "app-dashboard",
  standalone: true,
  imports: [RouterLink, DatePipe, ObjectivesComponent],
  template: `
    <div class="d-flex flex-wrap justify-content-between gap-3 mb-4">
      <div>
        <h1 class="h2 fw-bold">Tableau de bord</h1>
        <p class="text-secondary">
          Synthèse des rapports accessibles à votre compte.
        </p>
      </div>
      @if (auth.isCommercial()) {
        <div class="d-flex flex-wrap gap-2 align-self-start">
          <a
            routerLink="/rapports"
            [queryParams]="{ nouveau: 1 }"
            class="btn btn-primary"
            ><i aria-hidden="true" class="bi bi-plus-lg me-2"></i>Rédiger un
            rapport</a
          >
          <a routerLink="/rapports" class="btn btn-outline-primary"
            >Voir mes rapports</a
          >
        </div>
      } @else {
        <a routerLink="/rapports" class="btn btn-primary align-self-start"
          >Gérer les rapports</a
        >
      }
    </div>
    <app-objectives />
    @if (error()) {
      <div class="alert alert-danger" role="alert">
        {{ error() }}
        <button class="btn btn-sm btn-outline-danger" (click)="load()">
          Réessayer
        </button>
      </div>
    }
    @if (loading()) {
      <p role="status">Chargement…</p>
    } @else {
      <div class="row g-3 mb-4">
        @for (item of metrics(); track item.label) {
          <div class="col-6 col-xl-3">
            <div class="panel">
              <div class="metric">{{ item.value }}</div>
              <span class="text-secondary">{{ item.label }}</span>
            </div>
          </div>
        }
      </div>
      <section class="panel">
        <h2 class="h5">Rapports récents</h2>
        @for (r of reports().slice(0, 5); track r.id) {
          <div class="border-bottom py-3">
            <a routerLink="/rapports" class="tap-link">{{ r.title }}</a>
            <div class="small text-secondary">
              {{ r.authorName }} ·
              {{ r.createdAt | date: "dd/MM/yyyy HH:mm" }} ·
              {{ label(r.status) }}
            </div>
          </div>
        } @empty {
          <div class="empty">Aucun rapport pour le moment.</div>
        }
      </section>
    }
  `,
})
export class DashboardComponent {
  readonly auth = inject(AuthService);
  private api = inject(ReportService);
  readonly reports = signal<Report[]>([]);
  readonly error = signal("");
  readonly loading = signal(false);
  readonly label = statusLabel;
  readonly metrics = computed(() => [
    { label: "Rapports", value: this.reports().length },
    {
      label: "Brouillons",
      value: this.reports().filter((r) => r.status === "DRAFT").length,
    },
    {
      label: "À confirmer / corriger",
      value: this.reports().filter((r) => r.status === "RETURNED").length,
    },
    {
      label: "Rapports soumis",
      value: this.reports().filter((r) => r.status === "SUBMITTED").length,
    },
  ]);
  constructor() {
    this.load();
  }
  load() {
    this.loading.set(true);
    this.error.set("");
    this.api
      .list()
      .pipe(finalize(() => this.loading.set(false)))
      .subscribe({
        next: (r) => this.reports.set(r),
        error: (e) => this.error.set(apiError(e)),
      });
  }
}
