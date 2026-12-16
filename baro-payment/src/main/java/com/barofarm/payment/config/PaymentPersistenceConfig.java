package com.barofarm.payment.config;

import com.barofarm.config.JpaAuditingConfig;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration
@Import(JpaAuditingConfig.class)
public class PaymentPersistenceConfig {
}
