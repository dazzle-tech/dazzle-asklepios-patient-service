# Code Review Rules: patient-service

These rules come from about 1,000 review comments on 74 merged PRs (Feb to Nov 2026).
They are used by the automatic PR review (GitHub Action) and by the local `/team-review` command.
When a reviewer writes the same comment more than twice, add it here.

How to report:
- Comment on the exact line, in short and direct English, like the team's reviewers do.
- Say what to change, and give the fix when it's short.
- If the same issue repeats in one file, comment once and list the other lines. Don't post "same here" again and again.
- Label each comment with **[must]** (bug, data, security, or contract) or **[style]** (convention).
- Don't comment on things these rules and common sense don't cover. A short review is better than a noisy one.

---

## 1. Entities (`domain/`)

- **[must] Relations are objects, not raw ids.** A column that points to another table (patient, encounter, order, and so on) must be a `@ManyToOne` / `@JoinColumn` relation, not a `Long patientId`. *("why it is not a join column?")*
- **[must] Audit columns come from `AbstractAuditingEntity<Long>`.** Never declare `createdBy`, `createdDate`, `lastModifiedBy`, or `lastModifiedDate` by hand, and never set them in a service. They fill themselves.
- **[must] Match the database.** Required columns use `nullable = false`, and the same constraint goes in the DTO (`@NotNull` / `@NotBlank`). Columns with a DB default get the same default in Java. `precision`/`scale` and length match the Liquibase definition. `text` columns use `columnDefinition = "text"` with no length limit.
- **[must] Lombok `@Builder` with field defaults needs `@Builder.Default`.** Otherwise the default is silently `null`.
- **[must] Status and type fields are enums** (`@Enumerated(EnumType.STRING)`), not free `String`s. Enum values must match what the code compares against (for example `CANCELLED`, not `CANCEL`).
- **[must] Dates of actions are date-time.** `cancelledDate`, `resolvedDate`, and similar fields are `Instant`, not `LocalDate`.
- **[must] No `FetchType.EAGER`.** Use `@EntityGraph` in the repository when related data is needed.
- **[style]** No log/history domain object unless it's really queried as an entity. Ask why it was added.
- **[style]** No `UniqueConstraint` that isn't in the DB.
- **[style]** Column names are clear: don't add words like `lov` to them.

## 2. DTOs and VMs

- **[must] Required input is validated by annotations**: `@NotNull`, `@NotBlank`, `@Positive`, and so on, on the DTO, with `@Valid` on the controller parameter. Don't write manual `if (x == null)` checks in the controller or service.
- **[must] Create DTOs contain only what the user enters on create.** Fields set by later actions (`cancelledBy`, `cancelledDate`, `cancellationReason`, `resolvedBy`, and so on) don't belong there. Fields that can't be changed don't belong in update DTOs.
- **[must] Cancel and reject actions need a required reason.** The cancel/reject DTO's reason is `@NotBlank`.
- **[must] "Who" and "when" never come from the client.** The acting user comes from `SecurityUtils.getCurrentUserLogin()`, through the service's `currentUsername()` helper that throws `BadRequestAlertException` when it's empty. The time is `Instant.now()` on the server. Don't take them from the DTO or from `createdBy`/`lastModifiedBy`.
- **[style] No ResponseVM that only copies the entity.** If the response returns the same fields as the domain (audit fields included), return the domain directly and delete the VM. Response-only shapes are named `...VM`, and input shapes are named `...DTO`.
- **[style]** Delete unused DTOs, VMs, and classes in the same PR.

## 3. Controllers (`web/rest/`)

- **[must] URL structure:** `@RequestMapping("/api/patient")` on the class, and the resource path on **each method**:
  `@GetMapping("/diagnostic-orders/by-encounter/{encounterId}")`. Don't put `/vital-signs` or similar on the class mapping. Use plural kebab-case resource names, `by-<parent>/{id}` for filters, and no trailing `/`.
- **[must] No repository in a controller.** The controller calls a service method.
- **[must] One endpoint does one thing.** No boolean flag that switches between two behaviours. Split it into two APIs. Same for service methods: *"don't mix features"*.
- **[must] Errors go through `BadRequestAlertException`** (the project's error class), not a generic `RuntimeException` or a hand-built response.
- **[must] Validate state transitions.** For example, check the encounter status before finishing an amendment, validate submitted/rejected/confirmed transitions, and check permissions on start *and* finish.
- **[style]** Every endpoint logs `LOG.debug("REST request to ...")` with the key parameters. Use the class's `LOG`, not `System.out`. Never log in repositories.
- **[style]** Return the typed object (`ResponseEntity<PatientProblem>`), not `Object`.
- **[style]** Simple input validation (not-null, `isAfter` for date ranges) belongs in the controller or DTO annotations. Business rules belong in the service.

## 4. Repositories

- **[must] Prefer derived JPA queries over `@Query`.** Use `findByEncounter_IdAndStatus`, `existsBy...`, `findDistinct...By...`, and similar. Native or JPQL `@Query` needs a real reason, and the PR must say why.
- **[must] Don't use `@Param`** when a derived query works.
- **[style]** Use `existsBy...` for boolean checks instead of loading the entity. Don't add `.distinct()` when the query is already distinct.
- **[style]** Delete unused repository methods.

## 5. Services

- **[must] No `EntityManager` in services.** Use the repository (`getReferenceById`, `findById`).
- **[must] Never swallow exceptions.** An empty `catch`, or a catch that returns a default, hides real problems. Log the error or throw.
- **[must] Dynamic SQL (`JdbcTemplate`) must validate identifiers** (table and column names), filter by `table_schema = 'public'`, and stay in a dedicated reader/writer class. Raise every new `JdbcTemplate` use for discussion.
- **[must] Validate business input**: quantities > 0, required references present (encounter, patient), and a non-null result before calling `.processed()` or similar.
- **[must] No hard-coded config** (hours, cron, URLs, facility names). Put it in `application-*.yml` as a property.
- **[style] Don't create a new `...StatusService` or similar for logic that belongs to the module's main service.** Classes that aren't Spring services are named `...Helper` or `...Client`, not `...Service`.
- **[style] Repeated code → one shared method** (the same query, mapping, or validation in several places).
- **[style]** Use `Objects.equals`, `Collectors.joining`, and `Collectors.toMap` instead of hand-written equals, `reduce`, or nested loops. Use a `Map` lookup instead of searching a list in a loop.
- **[style]** `save` vs `saveAndFlush`: don't call both.

## 6. Naming and clean-up

- **[style] Clear names.** No `a`, `b`, `e`, `n`, `t`, `cb`, or `spec` outside tiny lambdas. Name `repository` fields specifically, like `patientProblemRepository`. Method names say what they do: is it a create or a get?
- **[style] Imports:** no wildcard `*` imports, no unused imports, and no fully qualified class names inline. Import them.
- **[style] Comments:** no Arabic comments, no leftover/obvious comments (`// Liquibase: varchar(150)`), and no commented-out code.
- **[must] Config files:** don't commit `application-dev.yml` or other config when there's no real config change. Check that a merge didn't remove other people's settings.
- **[must] Unexplained deletions:** if the diff deletes existing code that isn't part of the task, ask why.
