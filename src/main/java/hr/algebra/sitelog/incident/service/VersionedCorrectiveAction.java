package hr.algebra.sitelog.incident.service;

/**
 * A corrective action with the current version of its incident - the aggregate root whose
 * version every change of an action must send back ({@code incidentVersion}).
 */
public record VersionedCorrectiveAction(CorrectiveActionView action, Long incidentVersion) {
}
