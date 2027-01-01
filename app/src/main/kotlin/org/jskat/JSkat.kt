package org.jskat

import org.jskat.tournament.TournamentCommand
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    if (TournamentCommand.handles(args)) {
        exitProcess(TournamentCommand().execute(args, System.out, System.err))
    }
    JSkatFX.main(args, ApplicationVersion.VALUE)
}
