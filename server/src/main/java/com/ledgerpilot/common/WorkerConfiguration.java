package com.ledgerpilot.common;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 8.1. Job scheduling is enabled only in the private non-HTTP process. */
@Configuration
@Profile("worker")
@EnableScheduling
public class WorkerConfiguration {}
