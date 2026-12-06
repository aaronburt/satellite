package uk.co.aaronburt.satellite.model

@Suppress("LongParameterList") // a fixture with a default for every field
internal fun posted(
    packageName: String = "com.example.chat",
    key: String = "0|com.example.chat|1|null|10100",
    title: String = "Anna",
    text: String = "Dinner at 7?",
    at: Long = 1_000_000L,
    ongoing: Boolean = false,
    groupSummary: Boolean = false
) = NotificationEvent(
    action = NotificationAction.POSTED,
    key = key,
    packageName = packageName,
    appName = "Chat",
    title = title,
    text = text,
    postedAtMillis = at,
    ongoing = ongoing,
    groupSummary = groupSummary,
)

internal fun removed(
    packageName: String = "com.example.chat",
    key: String = "0|com.example.chat|1|null|10100",
    postedAt: Long = 1_000_000L,
    at: Long = 1_005_000L
) = NotificationEvent(
    action = NotificationAction.REMOVED,
    key = key,
    packageName = packageName,
    appName = "Chat",
    postedAtMillis = postedAt,
    timestampMillis = at,
)
