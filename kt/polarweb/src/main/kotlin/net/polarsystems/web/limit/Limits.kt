package net.polarsystems.web.limit

/** The default rules. Keys are built by the caller, e.g. `"signin:ip:$rateKey"`. */
object Rules {
    val signinIp = Rule(20, 5.0)
    val signinAccount = Rule(30, 3.0)
    val signupIp = Rule(5, 0.1)
    val emailSendAccount = Rule(5, 0.2)
    val emailSendDestination = Rule(5, 0.2) // per (address, client): 5, then one per 5 minutes
    val emailGlobal = Rule(60, 30.0)
    val codeVerifyIp = Rule(30, 10.0)
    val stepUpAccount = Rule(10, 2.0)
    val generalIp = Rule(300, 300.0)
    val argon2Global = Rule(8, 240.0)
    val argon2Trusted = Rule(8, 240.0) // password checks that came with a valid device cookie
    val emailSendDestinationAll = Rule(10, 10.0 / 60) // per address over every client: 10 an hour
}
