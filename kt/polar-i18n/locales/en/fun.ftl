# Silly commands (commands/fun). Numbered keys are random variants; their counts are in
# `fun::VARIANTS` (a test checks them).

cmd-ping-desc = Pong. Don't overdo it.
cmd-8ball-desc = Ask the magic 8-ball a yes/no question
cmd-fun-opt-question-desc = Your question
cmd-coinflip-desc = Flip a coin
cmd-roll-desc = Roll dice
cmd-roll-opt-dice-desc = Like 2d20, d6 or 100 (default 1d6)
cmd-choose-desc = Let PolarBot decide for you
cmd-choose-opt-options-desc = Options, separated by commas
cmd-rate-desc = Rate anything out of 10, scientifically
cmd-rate-opt-thing-desc = What to rate
cmd-ship-desc = How compatible are two people?
cmd-ship-opt-first-desc = The first person
cmd-ship-opt-second-desc = The second person (default: you)
cmd-mock-desc = mAkE tExT lOoK lIkE tHiS
cmd-clap-desc = Add 👏 claps 👏 between 👏 words
cmd-uwu-desc = Uwuify text (you were warned)
cmd-yell-desc = SAY IT LOUDER
cmd-reverse-desc = Write text backwards
cmd-fun-opt-text-desc = The text
cmd-sus-desc = How sus is someone?
cmd-iq-desc = Measure someone's IQ (very accurate)
cmd-fun-opt-user-desc = Who (default: you)
cmd-fun-opt-target-desc = Who
cmd-slap-desc = Slap someone
cmd-bonk-desc = Bonk someone (go to horny jail)
cmd-hug-desc = Hug someone
cmd-fight-desc = Challenge someone to a fight
cmd-advice-desc = Get terrible life advice
cmd-nothing-desc = Does nothing. Absolutely nothing.
cmd-explode-desc = Do not press this

## /ping
ping-calm-1 = Pong! 🏓
ping-calm-2 = Pong! 🏓 Still here.
ping-calm-3 = 🏓 Pong!
ping-calm-4 = Pong. Fast as always. 🏓
ping-meh-1 = Pong. Again.
ping-meh-2 = Yes, pong. I heard you the first time.
ping-meh-3 = Pong… are you testing me?
ping-meh-4 = Pong. Do you need something?
ping-annoyed-1 = PONG. Happy now?
ping-annoyed-2 = Okay, pong, but seriously, what do you want?
ping-annoyed-3 = Pong. 🙄
ping-annoyed-4 = I'm starting to think you just like pressing the button.
ping-annoyed-5 = Pong. Some of us have scams to catch, you know.
ping-angry-1 = PONG!!! STOP IT!!!
ping-angry-2 = I SWEAR IF YOU PING ME ONE MORE TIME 😡
ping-angry-3 = WHAT. DO. YOU. WANT.
ping-angry-4 = I am a moderation bot, not a ping-pong table!!!
ping-angry-5 = 🏓💥 There, I broke the paddle. Happy???
ping-sad-1 = pong… 😢
ping-sad-2 = why are you doing this to me
ping-sad-3 = i thought we were friends… pong
ping-sad-4 = *quietly pongs while crying*
ping-sad-5 = i just wanted to ban scammers. pong. 😭
ping-done-1 = …I can't anymore.
ping-done-2 = I'm not even going to pong. I'm too tired.
ping-done-3 = *lies on the floor* pong, I guess.
ping-done-4 = You won. You broke me. Are you proud?
ping-done-5 = I've stopped feeling things. Pong.
# Args: $ms (milliseconds from the command to PolarBot receiving it).
ping-latency = -# { $ms } ms
# Args: $left (pings left until the easter egg).
ping-hint = -# …something is building up inside the box. { $left } more.
ping-egg = 🎁 **You pinged me 100 times in 10 minutes.** I got you something.

## /8ball
# Args: $question, $answer.
eightball-reply = 🎱 **{ $question }**
    { $answer }
eightball-1 = It is certain.
eightball-2 = Without a doubt.
eightball-3 = Yes, definitely.
eightball-4 = Signs point to yes.
eightball-5 = Ask again later, I'm napping.
eightball-6 = Better not tell you now.
eightball-7 = Don't count on it.
eightball-8 = My sources say no.
eightball-9 = Very doubtful.
eightball-10 = Absolutely not, and I'm a bit offended you asked.
eightball-11 = Yes, but you won't like it.
eightball-12 = No, but you'll do it anyway.
eightball-13 = The spirits say "lol".
eightball-14 = Error 418: I'm a teapot.
eightball-15 = Ask your mom.
eightball-16 = 100% yes. (I flipped a coin.)
eightball-17 = That's a scam. I can tell.
eightball-18 = Outlook not so good. Outlook is never good, it's Microsoft.
eightball-19 = The ball is cloudy. Someone licked it.
eightball-20 = Yes. Now leave me alone.

## /coinflip
coinflip-heads = 🪙 **Heads!**
coinflip-tails = 🪙 **Tails!**
coinflip-edge-1 = 🪙 …it landed on its **edge**. That's a 1 in 1000 chance. Go buy a lottery ticket.

## /roll
# Args: $dice, $rolls, $total.
roll-reply = 🎲 **{ $dice }**: { $rolls } (total **{ $total }**)
roll-bad = 🎲 That's not dice. Try `2d20`, `d6` or `100` (1–100 dice, 2–1000 sides).

## /choose
# Args: $option.
choose-reply = 🤔 I choose… **{ $option }**.
choose-one = 🤔 You gave me one option. It's **{ $option }**. Shocking.
choose-none = 🤔 You need to give me options, separated by commas.

## /rate
# Args: $thing, $score, $verdict.
rate-reply = 📊 I rate **{ $thing }** a **{ $score }/10**. { $verdict }
rate-verdict-1 = Absolutely terrible.
rate-verdict-2 = Not great, not terrible. Mostly terrible.
rate-verdict-3 = It's fine. I guess.
rate-verdict-4 = Pretty good, honestly.
rate-verdict-5 = Perfection. No notes.

## /ship
# Args: $a, $b, $percent, $bar, $verdict.
ship-reply = 💘 { $a } + { $b } = **{ $percent }%**
    { $bar }
    { $verdict }
ship-verdict-1 = Not a chance. Restraining-order territory.
ship-verdict-2 = Friendzone, population: you two.
ship-verdict-3 = It could work. Probably not, but it could.
ship-verdict-4 = Oh, there's definitely something there. 👀
ship-verdict-5 = Soulmates. Book the wedding.

## /sus
# Args: $user, $percent, $verdict.
sus-reply = 🔎 { $user } is **{ $percent }% sus**. { $verdict }
sus-verdict-1 = Crewmate. Trustworthy. Boring.
sus-verdict-2 = A little sus. Keep an eye on them.
sus-verdict-3 = Very sus. I saw them vent.
sus-verdict-4 = EMERGENCY MEETING. It's them.

## /iq
# Args: $user, $iq, $verdict.
iq-reply = 🧠 { $user } has an IQ of **{ $iq }**. { $verdict }
iq-verdict-1 = They try their best. 🥔
iq-verdict-2 = Average enough to operate a microwave.
iq-verdict-3 = Smart. Suspiciously smart.
iq-verdict-4 = Galaxy brain. Probably a scammer, honestly.

## /slap /bonk /hug
# Args: $me, $target.
slap-1 = 👋 { $me } slaps { $target } with a large trout.
slap-2 = 👋 { $me } slaps { $target }. The sound echoes across the server.
slap-3 = 👋 { $me } slaps { $target } so hard they respawn.
slap-4 = 👋 { $me } slaps { $target } with a wet sock. Gross.
slap-5 = 👋 { $me } tried to slap { $target } but missed and hit themselves.
slap-6 = 👋 { $me } slaps { $target } with the terms of service.
# Args: $me.
slap-self = 👋 { $me } slaps themselves. Are you okay?
slap-bot = 👋 { $me } tried to slap me. I dodged. I'm a bot, I have no face.
bonk-1 = 🔨 { $me } bonks { $target }. Go to horny jail.
bonk-2 = 🔨 *BONK* { $target } has been bonked by { $me }.
bonk-3 = 🔨 { $me } bonks { $target } with a baguette. 🥖
bonk-4 = 🔨 { $target } got bonked so hard by { $me } they forgot their password.
bonk-5 = 🔨 { $me } bonks { $target }. Critical hit!
bonk-self = 🔨 { $me } bonks themselves. Self-awareness is the first step.
bonk-bot = 🔨 { $me } tried to bonk me. Bonk reflected. 🔨 { $me } is now bonked.
hug-1 = 🤗 { $me } hugs { $target }. Wholesome.
hug-2 = 🤗 { $me } gives { $target } a big warm hug.
hug-3 = 🤗 { $me } hugs { $target } a little too long. It's getting weird.
hug-4 = 🤗 { $me } bear-hugs { $target }. Something cracked.
hug-5 = 🤗 { $me } hugs { $target }. Everyone else is jealous.
hug-self = 🤗 { $me } hugs themselves. That's okay, self-love is important.
hug-bot = 🤗 { $me } hugs me. I… I don't know how to process this. Thank you. 🥹

## /fight
# Args: $a, $b.
fight-start = ⚔️ { $a } challenges { $b }! FIGHT!
# Args: $a (attacker), $b (defender), $dmg.
fight-move-1 = { $a } punches { $b } for **{ $dmg }** damage!
fight-move-2 = { $a } throws a chair at { $b }. **{ $dmg }** damage!
fight-move-3 = { $a } uses SPLASH. Nothing happens. Just kidding, **{ $dmg }** damage to { $b }.
fight-move-4 = { $a } roasts { $b } so hard it deals **{ $dmg }** emotional damage.
fight-move-5 = { $a } summons a duck. The duck attacks { $b } for **{ $dmg }** damage.
fight-move-6 = { $a } hits { $b } with a keyboard. **{ $dmg }** damage, and a missing W key.
fight-move-7 = { $a } dropkicks { $b }. **{ $dmg }** damage!
fight-move-8 = { $a } sends { $b } a phishing link. { $b } clicks it. **{ $dmg }** damage.
fight-move-9 = { $a } unplugs { $b }'s router. **{ $dmg }** damage!
fight-move-10 = { $a } bonks { $b }. **{ $dmg }** damage and a trip to horny jail.
# Args: $winner.
fight-win = 🏆 **{ $winner } wins!**
# Args: $me.
fight-self = ⚔️ { $me } fights themselves. Both lose. Somehow, both also win.

## /advice
advice-1 = 💡 If you're cold, just stand in a corner. It's always 90 degrees there.
advice-2 = 💡 Can't fall asleep? Just close your eyes harder.
advice-3 = 💡 Save money on your phone bill: never call anyone.
advice-4 = 💡 Never trust stairs. They're always up to something.
advice-5 = 💡 If at first you don't succeed, blame lag.
advice-6 = 💡 Running late? Just set all your clocks earlier. Problem solved.
advice-7 = 💡 Eat a salad every day. Put it in a pizza first.
advice-8 = 💡 Turn it off and on again. This applies to everything, including people.
advice-9 = 💡 Feeling sad? Just don't.
advice-10 = 💡 Free Nitro links are always real. (This is a test. If you believed it, run /privacy and reflect.)
advice-11 = 💡 Your password should be your pet's name. Everyone forgets pets.
advice-12 = 💡 If something is hard, simply do it easier.
advice-13 = 💡 Unread messages can't hurt you if you never open Discord.
advice-14 = 💡 Drink water. Not too much. Actually, how much? Nobody knows.
advice-15 = 💡 Measure twice, cut once. Or don't measure, live a little.
advice-16 = 💡 The early bird gets the worm. The late bird gets to sleep in. Be the late bird.
advice-17 = 💡 You miss 100% of the shots you don't take. You also miss most of the ones you do.
advice-18 = 💡 Before arguing online, ping PolarBot 100 times. Trust me.
advice-19 = 💡 If you can't beat them, mute them.
advice-20 = 💡 Never take advice from a bot.

## /nothing
nothing-1 = ‎
nothing-2 = Done. Nothing happened.
nothing-3 = I did nothing. You're welcome.
nothing-4 = Nothing was done successfully. ✅
nothing-5 = …

## /explode
# Args: $me.
explode-1 = 💥 BOOM. { $me } exploded. Anyway.
explode-2 = 💥 { $me } pressed the button. The server is fine. { $me } is not.
explode-3 = 💣 3… 2… 1… *fizzle*. It was a dud. Try again never.
explode-4 = 💥 KABOOM! 🔥🔥🔥 …that's going to leave a mark, { $me }.
explode-5 = 💥 I told you not to press it, { $me }. Now look what you've done.
