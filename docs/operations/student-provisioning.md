# Student Provisioning Operations Guide

This document describes the operating model, recovery workflows, and rollout procedures for student web registration and Linux account provisioning (PROV-01).

---

## 1. Web vs. OS State Separation

- **Web Registration:** Teachers register students immediately in the web application (`IMPORT_STUDENTS` or web enrollment). Web user accounts, course enrollments, set-password tokens, and credential download batches commit immediately and independently of Linux account status.
- **Linux Account Provisioning (`PROVISION_STUDENTS`):** Linux OS user creation and course group membership operations are separate, admin-approved operations queued asynchronously.
- **Data Integrity:** A failure or partial execution during Linux provisioning **never** deletes web user accounts, revokes course enrollments, invalidates set-password tokens, or hides issued credentials.

---

## 2. Operation Outcome & JSON Result Format

`PROVISION_STUDENTS` operations store a versioned, structured JSON object in `server_operations.execution_result` upon completion or failure:

```json
{
  "kind": "student_provisioning",
  "version": 1,
  "summary": "1/2 targets provisioned successfully",
  "client_success": false,
  "completed": false,
  "reason": "incomplete_confirmations",
  "validation_error": false,
  "no_work": false,
  "requested_count": 2,
  "eligible_count": 2,
  "confirmed_count": 1,
  "unconfirmed_count": 1,
  "excluded_count": 0,
  "ineligible_confirmed_count": 0,
  "confirmed": ["student_a"],
  "unconfirmed": ["student_b"],
  "excluded": [],
  "excluded_reasons": {},
  "ineligible_confirmed": []
}
```

### Key Result Fields
- `completed`: `true` only when client reported success and every currently eligible target was confirmed by the client.
- `no_work`: `true` when there are no eligible targets at execution time (e.g., all requested students were withdrawn or inactive).
- `reason`:
  - `incomplete_confirmations`: One or more eligible targets were not confirmed.
  - `reported_failure`: Client reported explicit failure.
  - `invalid_confirmations`: Client provided malformed or unauthorized confirmations.
  - `course_archived` / `course_archive_in_flight`: Operation blocked due to course read-only state.

---

## 3. Reviewed Recovery Workflow

When a Linux provisioning operation fails, times out, or experiences partial success:

1. **Do NOT delete web accounts or re-upload CSV files.**
2. **Inspect the Linux Host:** Check `/etc/passwd` and `getent group <course_group>` to determine which accounts or group memberships were created before the failure.
3. **Request Provisioning Recovery:**
   - **UI:** Click **Request Linux provisioning** on the course's *Manage Students* page.
   - **REST:** Issue `POST /api/teacher/courses/{courseId}/students/provision` (requires `TEACHER` role).
4. **Approve & Execute:** An administrator approves the fresh PENDING `PROVISION_STUDENTS` operation. The client runner executes the additive operation. Existing accounts are detected (`getent passwd`) and skipped during `useradd`, while `usermod -aG` idempotently ensures group membership.

---

## 4. Operational Safety Rules & Constraints

- **Single-Operator Rule:** Only one client runner operator should execute approved operations for a host at a time to prevent concurrent command collisions.
- **No Automatic Rollback:** Partial OS changes (e.g. created Linux user accounts) are **never** automatically deleted or rolled back by the system.
- **No Shell or Password Mutation:** Provisioning never alters user login shells, sets Linux passwords, or unlocks locked accounts.
- **Legacy Operation Replacement:** Pending historical legacy `IMPORT_STUDENTS` operations should be rejected/cancelled and replaced with web registration plus provisioning recovery.

---

## 5. Rollout & Compatibility

- **Coordinated Rollout:** Server and client runner must be upgraded together.
- **Old Client Downgrade Caveat:** Clients older than PROV-01 do not recognize `PROVISION_STUDENTS` operations and will reject them as `Unsupported operation: PROVISION_STUDENTS`. Old clients must be upgraded before approving new provisioning work.
- **Test Environment Note:** All automated unit and integration tests utilize simulated boundary mocks or disposable database containers; no real privileged Linux commands execute during test execution.

## Course folder permissions (2750)

The course folder (`<FILES_ROOT>/<year>/<course>`) is `root:<course group>` with mode **2750**: members of the course group can
pass through it and list it, but cannot create, rename or delete anything at that level. Team folders are the exception
(`2770`, the team group writes there), and each student's own assignment folder is `0700` for that student.

- **New courses** get 2750 when they are created or renamed.
- **Folder provisioning** (`PROVISION_FOLDERS`) secures the course folder again after creating the child folders, so a missing
  course folder is not left with default permissions and an old 2770 one is repaired the next time the course is provisioned.
- **Courses that existed before this change** keep 2770 until one of the above happens. Repair them in one go, as root:
  ```bash
  sudo client/scripts/tighten-course-dirs.sh            # dry run, prints what would change
  sudo client/scripts/tighten-course-dirs.sh --apply
  ```
  It only touches `<year>/<course>` folders owned by `root` and a `c-*` group whose mode is exactly 2770, reports everything else
  and can be run again safely.
- **Parent folders** must be traversable by the course group: `<FILES_ROOT>` and the year folder are `root`-owned with mode 755
  (the student SFTP setup creates `<FILES_ROOT>` like that). The SFTP check in the end-to-end script walks a student, who is not
  root, from the files root to their own folder through the course folder.
- **Listing:** 2750 lets course members see the names of the course's folders (`assignments`, `projects`). If they should only pass
  through, use 2710 instead, at the price that students have to know the exact path of their folder.
