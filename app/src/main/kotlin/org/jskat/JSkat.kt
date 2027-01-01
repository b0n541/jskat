package org.jskat

import org.jskat.tournament.TournamentCommand

fun main(args: Array<String>) {
    if (TournamentCommand.handles(args)) {
        kotlin.system.exitProcess(TournamentCommand().execute(args, System.out, System.err))
    }
    JSkatFX.main(args, ApplicationVersion.VALUE)
}
