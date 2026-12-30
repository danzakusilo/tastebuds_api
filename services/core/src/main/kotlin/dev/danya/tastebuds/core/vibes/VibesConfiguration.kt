package dev.danya.tastebuds.core.vibes

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
internal class VibesConfiguration {
    @Bean
    fun wordTable() = WordTable.load()
}
