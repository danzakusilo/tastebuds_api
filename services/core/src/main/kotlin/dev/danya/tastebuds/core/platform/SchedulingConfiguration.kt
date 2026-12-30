package dev.danya.tastebuds.core.platform

import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling

@Configuration(proxyBeanMethods = false)
@ConditionalOnRole(Role.WORKER)
@EnableScheduling
internal class SchedulingConfiguration
