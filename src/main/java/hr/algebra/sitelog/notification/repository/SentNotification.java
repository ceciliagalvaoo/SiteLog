package hr.algebra.sitelog.notification.repository;

/**
 * Who already got a notification about which link (JPQL constructor projection of
 * {@link NotificationRepository#findSentSince}): the key the scheduled jobs de-duplicate on.
 */
public record SentNotification(Long recipientId, String link) {

}
