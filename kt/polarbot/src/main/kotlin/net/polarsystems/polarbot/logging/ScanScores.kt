package net.polarsystems.polarbot.logging

import net.polarsystems.polarbot.scanner.ScanScoreLog

/**
 * Every scan score goes to the activity log (Rust `LogEvent::ScanScore`, submitted by the scanner pipeline when the
 * guild logs at level 9; the pipeline checks the level before it translates the reasons). Never blocks: [LogDispatcher.submit]
 * only queues.
 */
fun scanScoreLog(logger: LogDispatcher): ScanScoreLog = ScanScoreLog { guild, e ->
    logger.submit(guild, LogEvent.ScanScore(e.channelId, e.messageId, e.userId, e.score, e.reasons))
}
