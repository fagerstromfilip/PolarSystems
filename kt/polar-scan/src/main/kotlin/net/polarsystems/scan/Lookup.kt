package net.polarsystems.scan

/** A set of registrable domains (threat list, adult list); the scanner only asks membership. */
fun interface DomainLookup {
    fun contains(registrable: String): Boolean
}
