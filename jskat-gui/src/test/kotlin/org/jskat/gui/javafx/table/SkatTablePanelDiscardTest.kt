package org.jskat.gui.javafx.table

import com.google.common.eventbus.EventBus
import org.assertj.core.api.Assertions.assertThat
import org.jskat.control.event.skatgame.CardDealEvent
import org.jskat.control.event.skatgame.GameStartedEvent
import org.jskat.control.event.table.*
import org.jskat.control.gui.action.JSkatAction
import org.jskat.control.gui.action.JSkatActionEvent
import org.jskat.data.DesktopSavePathResolver
import org.jskat.data.GameAnnouncement
import org.jskat.data.JSkatOptions
import org.jskat.data.SkatGameData.GameState
import org.jskat.gui.action.AbstractJSkatAction
import org.jskat.gui.action.main.StartSkatSeriesAction
import org.jskat.gui.javafx.JavaFxTestSupport
import org.jskat.gui.javafx.onFxThread
import org.jskat.util.*
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class SkatTablePanelDiscardTest {
    companion object {
        @BeforeAll
        @JvmStatic
        fun initializeOptions() {
            JSkatOptions.instance(DesktopSavePathResolver())
            JavaFxTestSupport.initializeToolkit()
        }
    }

    private val events = EventBus()
    private val skat = CardList(Card.H7, Card.D7)
    private val dealt = CardList(Card.entries.take(10))
    private val submissions = mutableListOf<Any>()
    private lateinit var table: TestTable

    private class TestTable(actions: Map<JSkatAction, AbstractJSkatAction>) : SkatTablePanel("local", actions) {
        val hand get() = userPanel.getHandCards().toList()
        val declaring get() = declaringPanel
        val schieberamsch get() = schieberamschPanel
    }

    @BeforeEach
    fun deal() {
        table = onFxThread {
            val submit = object : AbstractJSkatAction() {
                override fun actionPerformed(event: JSkatActionEvent) {
                    submissions.add(event.source)
                }
            }
            TestTable(mapOf(
                JSkatAction.START_LOCAL_SERIES to StartSkatSeriesAction(),
                JSkatAction.ANNOUNCE_GAME to submit,
                JSkatAction.SCHIEBEN to submit
            ))
        }
        events.register(table)
        events.post(GameStartedEvent(1, GameVariant.STANDARD, Player.MIDDLEHAND, Player.REARHAND, Player.FOREHAND))
        events.post(CardDealEvent(mapOf(Player.FOREHAND to dealt), skat))
    }

    @Test
    fun `picking up adds both cards and only a pair can be announced`() {
        events.post(DeclarerChangedEvent("local", Player.FOREHAND))
        events.post(SkatGameStateChangedEvent("local", GameState.PICKING_UP_SKAT))
        val announce = onFxThread {
            table.declaring.preselectGameTypeIfUnset(GameType.GRAND)
            table.declaring.pickUpActionControl.fire()
            table.declaring.announceActionControl
        }
        events.post(SkatGameStateChangedEvent("local", GameState.DISCARDING))
        events.post(SkatCardsPickedUpEvent("local", skat))
        onFxThread {
            assertThat(table.hand).hasSize(12).contains(Card.H7, Card.D7)
            assertThat(announce.isDisabled).isTrue()
        }
        events.post(SkatCardPutEvent("local", Card.H7))
        events.post(SkatCardPutEvent("local", Card.H7))
        onFxThread {
            assertThat(table.hand).hasSize(11)
            assertThat(announce.isDisabled).isTrue()
        }
        events.post(SkatCardPutEvent("local", Card.C7))
        events.post(SkatCardPutEvent("local", Card.D7))
        onFxThread {
            assertThat(table.hand).hasSize(10).contains(Card.D7)
            assertThat(announce.isDisabled).isFalse()
        }
        events.post(SkatCardTakenEvent("local", Card.H7))
        onFxThread { assertThat(announce.isDisabled).isTrue() }
        events.post(SkatCardPutEvent("local", Card.C8))
        onFxThread {
            announce.fire()
            assertThat(table.hand).hasSize(10).contains(Card.H7, Card.D7)
            assertThat((submissions.single() as GameAnnouncement).discardedCards.toList())
                .containsExactly(Card.C7, Card.C8)
        }
    }

    @Test
    fun `Schieben passes untouched even after another player discarded`() {
        events.post(SkatGameStateChangedEvent("local", GameState.SCHIEBERAMSCH))
        events.post(ActivePlayerChangedEvent("local", Player.MIDDLEHAND))
        events.post(SkatCardsPickedUpEvent("local", skat))
        events.post(SkatCardsChangedEvent("local", CardList(Card.H8, Card.D8)))
        events.post(ActivePlayerChangedEvent("local", Player.FOREHAND))
        events.post(SkatCardPutEvent("local", Card.C7))
        onFxThread {
            table.schieberamsch.schiebenActionControl.fire()
            assertThat((submissions.single() as CardList).isEmpty).isTrue()
            assertThat(table.hand).containsExactlyInAnyOrderElementsOf(dealt)
        }
    }

    @Test
    fun `Schieben requires two cards after pickup even if a discard is undone`() {
        events.post(SkatGameStateChangedEvent("local", GameState.SCHIEBERAMSCH))
        events.post(ActivePlayerChangedEvent("local", Player.FOREHAND))
        val schieben = onFxThread {
            table.schieberamsch.pickUpActionControl.fire()
            table.schieberamsch.schiebenActionControl.also { it.fire() }
        }
        events.post(SkatCardsPickedUpEvent("local", skat))
        onFxThread {
            assertThat(table.schieberamsch.discardPanel.isVisible).isTrue()
            schieben.fire()
        }
        events.post(SkatCardPutEvent("local", Card.C7))
        onFxThread { schieben.fire() }
        events.post(SkatCardTakenEvent("local", Card.C7))
        onFxThread {
            schieben.fire()
            assertThat(submissions).isEmpty()
        }
        events.post(SkatCardPutEvent("local", Card.H7))
        events.post(SkatCardPutEvent("local", Card.D7))
        onFxThread {
            schieben.fire()
            assertThat((submissions.single() as CardList).toList()).containsExactly(Card.H7, Card.D7)
            assertThat(table.hand).containsExactlyInAnyOrderElementsOf(dealt)
        }
    }
}
