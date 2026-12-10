package com.store.traveltools.order;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;

import com.store.traveltools.order.dto.AdminOrderSummaryResponse;

// Extends the bare Repository marker instead of JpaRepository so that only the operations declared here
// exist. In particular there are no delete methods: orders are never deleted (they are cancelled), and
// the absence of any delete operation is how the application enforces that.
public interface OrderRepository extends Repository<Order, Long> {

    Order save(Order order);

    void flush();

    // The entity graph loads the items in the same query as the order (a join), instead of one extra
    // lazy query when the items are first read.
    @EntityGraph(attributePaths = "items")
    Optional<Order> findByOrderNumber(String orderNumber);

    // The customer-facing lookup: only the random access token may expose an order's details publicly.
    @EntityGraph(attributePaths = "items")
    Optional<Order> findByAccessToken(UUID accessToken);

    @EntityGraph(attributePaths = "items")
    Optional<Order> findById(Long id);

    // SELECT ... FOR UPDATE on the order alone (PostgreSQL can't lock the nullable side of the outer join an
    // entity graph would add; the items are read afterwards). Taken by every admin status change, so two changes
    // of the same order - e.g. two cancels returning the stock - run one after the other.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.id = :id")
    Optional<Order> lockById(@Param("id") Long id);

    // The admin list, newest first, one row per order with its item count (a subquery, not loaded items). A null
    // filter matches everything.
    @Query(value = """
                    select new com.store.traveltools.order.dto.AdminOrderSummaryResponse(
                        o.id, o.orderNumber, o.status, o.firstName, o.lastName, o.deliveryAddress.city,
                        o.totalPrice, size(o.items), o.createdAt)
                    from Order o
                    where (:status is null or o.status = :status)
                      and (:orderNumber is null or o.orderNumber = :orderNumber)
                    order by o.createdAt desc, o.id desc
                    """,
            countQuery = """
                    select count(o) from Order o
                    where (:status is null or o.status = :status)
                      and (:orderNumber is null or o.orderNumber = :orderNumber)
                    """)
    Page<AdminOrderSummaryResponse> findForAdmin(@Param("status") OrderStatus status,
            @Param("orderNumber") String orderNumber, Pageable pageable);
}
