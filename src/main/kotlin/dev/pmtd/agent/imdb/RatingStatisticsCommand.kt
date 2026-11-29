package dev.pmtd.agent.imdb

import dev.pmtd.agent.formatRatingDistribution
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component

@Component
@Profile("postgres")
@ConditionalOnProperty(prefix = "pmtd.command", name = ["imdb-stats"], havingValue = "true")
internal class RatingStatisticsCommand(private val history: ImdbHistoryRepository) : ApplicationRunner {
    override fun run(args: ApplicationArguments) {
        println(formatRatingDistribution(history.ratingDistribution()))
    }
}
