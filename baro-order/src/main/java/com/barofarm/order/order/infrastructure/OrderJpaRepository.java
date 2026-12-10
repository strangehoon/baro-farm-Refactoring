package com.barofarm.order.order.infrastructure;

import com.barofarm.order.order.domain.Order;
import com.barofarm.order.order.domain.OrderStatus;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Query;

public interface OrderJpaRepository extends JpaRepository<Order, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from #{#entityName} o where o.id = :id")
    java.util.Optional<Order> findByIdForUpdate(@Param("id") UUID id);

    Page<Order> findByUserIdOrderByCreatedAtDesc(UUID userId, Pageable pageable);
    java.util.Optional<Order> findByUserIdAndRequestKey(UUID userId, UUID requestKey);
    List<Order> findTop100ByStatusAndCreatedAtBeforeOrderByCreatedAtAsc(
        OrderStatus status,
        LocalDateTime cutoff
    );
}
