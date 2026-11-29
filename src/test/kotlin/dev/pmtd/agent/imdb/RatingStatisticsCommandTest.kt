package dev.pmtd.agent.imdb

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.jupiter.api.parallel.Resources
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.boot.DefaultApplicationArguments
import org.springframework.boot.test.context.runner.ApplicationContextRunner

class RatingStatisticsCommandTest {
    @Test
    @ResourceLock(Resources.SYSTEM_OUT)
    fun `enabled postgres command receives repository and prints distribution`() {
        val repository = mock(ImdbHistoryRepository::class.java)
        `when`(repository.ratingDistribution()).thenReturn(mapOf(2 to 3L, 10 to 5L))
        ApplicationContextRunner()
            .withUserConfiguration(RatingStatisticsCommand::class.java)
            .withBean(ImdbHistoryRepository::class.java, java.util.function.Supplier { repository })
            .withPropertyValues("spring.profiles.active=postgres", "pmtd.command.imdb-stats=true")
            .run { context ->
                assertThat(context).hasSingleBean(RatingStatisticsCommand::class.java)
                val captured = ByteArrayOutputStream()
                val original = System.out
                try {
                    PrintStream(captured, true, Charsets.UTF_8).use { output ->
                        System.setOut(output)
                        context.getBean(RatingStatisticsCommand::class.java).run(DefaultApplicationArguments())
                    }
                } finally {
                    System.setOut(original)
                }
                assertThat(captured.toString(Charsets.UTF_8)).contains("Rating distribution:", "2: 3", "10: 5", "1: 0")
            }
    }

    @Test
    fun `stats command is absent without its property or postgres profile`() {
        val runner = ApplicationContextRunner()
            .withUserConfiguration(RatingStatisticsCommand::class.java)
            .withBean(ImdbHistoryRepository::class.java, java.util.function.Supplier { mock(ImdbHistoryRepository::class.java) })
        runner.withPropertyValues("spring.profiles.active=postgres").run { context ->
            assertThat(context).doesNotHaveBean(RatingStatisticsCommand::class.java)
        }
        runner.withPropertyValues("pmtd.command.imdb-stats=true").run { context ->
            assertThat(context).doesNotHaveBean(RatingStatisticsCommand::class.java)
        }
    }
}
