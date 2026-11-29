package co.godecaf.light.ui

/**
 * Every sentence a person can read in the tool. The founder writes the copy: each line says
 * whether he has approved it or it is still a draft. Sentence case, plain, literal.
 */
object Strings {
    const val TITLE = "Decaf" // approved by Ali 2026-11-17

    // pairing
    const val PAIR_EXPLAIN = "On your Mac, open Decaf's settings and choose Add a Light Phone. Then scan the code it shows." // approved by Ali 2026-11-17
    const val PAIR_SCAN = "Scan" // approved by Ali 2026-11-17
    const val PAIR_SCAN_TITLE = "Scan the code" // approved by Ali 2026-11-17
    const val PAIR_WORKING = "Pairing with your Mac" // approved by Ali 2026-11-17
    const val PAIR_NOT_A_CODE = "That is not a Decaf code. Scan the one on your Mac." // approved by Ali 2026-11-17
    const val PAIR_REFUSED = "Your Mac did not accept this phone. Show a new code on the Mac and scan it again." // approved by Ali 2026-11-17
    const val PAIR_FAILED = "Pairing did not finish. Scan again." // approved by Ali 2026-11-17

    // the list
    const val VIEW_IMPORTANT = "Important" // approved by Ali 2026-11-17
    const val VIEW_UNREAD = "Unread" // approved by Ali 2026-11-17
    const val VIEW_ALL = "All" // approved by Ali 2026-11-17
    const val VIEW_CODES = "Codes" // DRAFT
    const val EMPTY_IMPORTANT = "Nothing important." // approved by Ali 2026-11-17
    const val EMPTY_UNREAD = "Nothing unread." // approved by Ali 2026-11-17
    const val EMPTY_ALL = "No conversations." // approved by Ali 2026-11-17
    const val CODES_EMPTY = "No codes in the last day." // DRAFT
    const val OLDER = "Older" // approved by Ali 2026-11-17
    const val SENT_NOTE = "Sent." // approved by Ali 2026-11-17
    const val FIND = "Search" // approved by Ali 2026-11-17
    const val NEW = "New message" // approved by Ali 2026-11-17
    const val LOADING = "Loading" // DRAFT

    // settings
    const val SETTINGS = "Settings" // DRAFT
    const val PAIRED_WITH = "Paired with %s" // DRAFT
    const val KEEPS_NOTHING = "Your messages stay on your Mac. This phone keeps only the pairing." // DRAFT

    // unpair
    const val UNPAIR = "Unpair this phone" // approved by Ali 2026-11-17
    const val UNPAIR_CONFIRM = "Unpair this phone from your Mac? You will need a new code from the Mac to use Decaf here again." // approved by Ali 2026-11-17
    const val UNPAIR_YES = "Unpair" // approved by Ali 2026-11-17

    // the thread
    const val EARLIER = "Earlier" // approved by Ali 2026-11-17
    const val LATER = "Later" // DRAFT
    const val REPLY = "Reply" // approved by Ali 2026-11-17
    const val DONE = "Done" // DRAFT
    const val SEND = "Send" // approved by Ali 2026-11-17
    const val SENDING = "Sending" // approved by Ali 2026-11-17
    const val NOT_SENT = "Not sent" // approved by Ali 2026-11-17
    const val NOT_CONFIRMED = "Your Mac has not confirmed this yet" // approved by Ali 2026-11-17
    const val KIND_PHOTO = "Photo" // approved by Ali 2026-11-17
    const val KIND_VIDEO = "Video" // approved by Ali 2026-11-17
    const val KIND_AUDIO = "Voice note" // approved by Ali 2026-11-17
    const val KIND_FILE = "File" // approved by Ali 2026-11-17

    // find and new
    const val FIND_TITLE = "Search" // approved by Ali 2026-11-17
    const val NEW_TITLE = "Who to" // approved by Ali 2026-11-17
    const val FIND_NONE = "Nothing found." // DRAFT
    const val FIND_AGAIN = "Search again" // approved by Ali 2026-11-17
    const val EDIT = "Edit" // approved by Ali 2026-11-17

    // status lines
    const val TRY_AGAIN = "Try again" // approved by Ali 2026-11-17
    const val STATION_AWAY = "Your Mac is not answering." // approved by Ali 2026-11-17
    const val NO_NETWORK = "This phone has no connection." // approved by Ali 2026-11-17
    const val BUSY = "The connection is busy. Wait a moment." // approved by Ali 2026-11-17
    const val NO_TICKET = "This phone cannot reach your Mac right now." // approved by Ali 2026-11-17
    const val PAYWALL = "Decaf on your Mac needs a subscription." // approved by Ali 2026-11-17
    const val NOT_PAIRED = "This phone is not paired with a Mac." // approved by Ali 2026-11-17
    const val LIMITED = "All is turned off in Decaf's settings on your Mac." // approved by Ali 2026-11-17
    const val NOT_FOUND = "Your Mac does not have this conversation." // approved by Ali 2026-11-17
    const val TROUBLE = "Your Mac could not do that." // approved by Ali 2026-11-17
    const val SLOW = "Too many messages. Wait a minute." // DRAFT
    const val TOO_LONG = "That message is too long." // DRAFT
}
