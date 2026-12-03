package net.polarsystems.polarbot.db

// The database connection and the migrator live in `kt/polar-db`, shared with PolarManager (ruling R5-4); these
// aliases keep the bot's `db` package as it was.

typealias Db = net.polarsystems.db.Db
typealias Migrator = net.polarsystems.db.Migrator
typealias Migration = net.polarsystems.db.Migration
typealias MigrationException = net.polarsystems.db.MigrationException

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
