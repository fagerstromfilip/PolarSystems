# /gif and the "Make GIF" message command: an image as a GIF, optionally with a caption.

cmd-gif-desc = Turn an image into a GIF, optionally with a caption on top
cmd-gif-opt-image-desc = The image (PNG, JPEG, WebP or GIF, animated too)
cmd-gif-opt-caption-desc = Text in a white bar above the image

gif-err-no-image = That message has no image I can use. Attach a PNG, JPEG, WebP or GIF.
gif-err-unsupported = I can only read PNG, JPEG, WebP and GIF images.
# Args: $mb (the limit in MiB).
gif-err-too-large = That image is too large (at most { $mb } MiB and 4096 × 4096 pixels).
gif-err-decode = I could not read that image.
gif-err-encode = I could not make a GIF of that image small enough to send.
gif-err-download = I could not download the image. Try again in a moment.
gif-err-busy = I'm making a lot of GIFs right now. Try again in a moment.
# Args: $secs.
gif-err-cooldown = Slow down: you can make another GIF in { $secs } s.

cmd-steal-desc = Make a GIF of the newest image someone else posted here
cmd-steal-opt-from-desc = Only steal from this person
# Args: $user.
steal-done = 🫳 Stolen from { $user }.
steal-err-none = Nobody else posted an image in the last 50 messages here.
steal-err-none-from = That person has no image in the last 50 messages here.
steal-err-no-access = I can't read this channel. Add PolarBot to the server (with Read Message History), or right-click the image → Apps → Make GIF.
steal-err-no-history = You can't read this channel's message history, so I won't steal from it for you.
