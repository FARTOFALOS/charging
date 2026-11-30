package com.chargewatch;

/** Immutable UI/audit result. An acknowledgement is not proof that energy is flowing. */
final class CommandResult {
    enum Status { QUEUED, SENT, ACKNOWLEDGED, CONFIRMED, REJECTED, UNKNOWN }
    final String id, label, detail;
    final Status status;
    final long at;
    final boolean userInitiated;
    CommandResult(String id, String label, Status status, String detail) {
        this(id, label, status, detail, false);
    }
    CommandResult(String id, String label, Status status, String detail, boolean userInitiated) {
        this.id = id; this.label = label; this.status = status; this.detail = detail;
        this.userInitiated = userInitiated;
        this.at = System.currentTimeMillis();
    }
}
