package com.store.traveltools.order;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.store.traveltools.common.dto.PageResponse;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.NotFoundException;
import com.store.traveltools.media.MediaUrls;
import com.store.traveltools.order.dto.AdminOrderItemResponse;
import com.store.traveltools.order.dto.AdminOrderResponse;
import com.store.traveltools.order.dto.AdminOrderSearchRequest;
import com.store.traveltools.order.dto.AdminOrderSummaryResponse;
import com.store.traveltools.product.ProductVariant;
import com.store.traveltools.product.ProductVariantRepository;

// Order management for admins: listing orders and moving them through their life cycle (OrderStatus). Orders are
// never deleted; an order that won't go ahead is cancelled, which returns its units to stock (checkout took them
// when the order was placed).
@Service
@Transactional(readOnly = true)
public class AdminOrderService {

    private final OrderRepository orderRepository;
    private final ProductVariantRepository productVariantRepository;
    private final MediaUrls mediaUrls;

    public AdminOrderService(OrderRepository orderRepository, ProductVariantRepository productVariantRepository,
            MediaUrls mediaUrls) {
        this.orderRepository = orderRepository;
        this.productVariantRepository = productVariantRepository;
        this.mediaUrls = mediaUrls;
    }

    public PageResponse<AdminOrderSummaryResponse> listOrders(AdminOrderSearchRequest request) {
        Page<AdminOrderSummaryResponse> page = orderRepository.findForAdmin(request.status(), request.orderNumber(),
                PageRequest.of(request.page(), request.size()));
        return new PageResponse<>(page.getContent(), page.getNumber(), page.getSize(), page.getTotalElements(),
                page.getTotalPages());
    }

    public AdminOrderResponse getOrder(Long id) {
        return toResponse(orderRepository.findById(id).orElseThrow(() -> notFound(id)));
    }

    // Locks the order, so two changes of it run one after the other: of two cancels, the second finds the order
    // already cancelled and is rejected, so its units are returned once. A cancel then locks the order's variants,
    // sorted by id as checkout does (PROJECT.md: order -> variants), and returns each line's quantity - also to a
    // variant deactivated since. A running checkout of those variants finishes first; the next one sees the
    // returned units.
    @Transactional
    public AdminOrderResponse changeStatus(Long id, OrderStatus next) {
        Order order = orderRepository.lockById(id).orElseThrow(() -> notFound(id));
        if (!order.getStatus().canChangeTo(next)) {
            throw new ConflictException("An order that is %s can't become %s.".formatted(order.getStatus(), next));
        }
        if (next == OrderStatus.CANCELLED) {
            returnStock(order);
        }
        order.changeStatus(next);
        orderRepository.flush();
        return toResponse(order);
    }

    // A failure anywhere here (e.g. a stock that would exceed the int range) is an exception that rolls back the
    // whole transaction: every variant keeps its stock, and the order stays as it was.
    private void returnStock(Order order) {
        Map<Long, Integer> quantities = order.getItems().stream()
                .collect(Collectors.toMap(OrderItem::getProductVariantId, OrderItem::getQuantity, Math::addExact));
        List<ProductVariant> variants = productVariantRepository.lockAllByIdOrderById(quantities.keySet());
        // Cannot happen while order_items' foreign key blocks deleting a variant an order refers to. If it ever does,
        // it is a data bug: fail (500, rolled back) rather than cancel without returning those units.
        if (variants.size() != quantities.size()) {
            throw new IllegalStateException(
                    "Order %s refers to product variants that no longer exist.".formatted(order.getOrderNumber()));
        }
        for (ProductVariant variant : variants) {
            variant.increaseStock(quantities.get(variant.getId()));
        }
    }

    private static NotFoundException notFound(Long id) {
        return new NotFoundException("Order not found: " + id);
    }

    private AdminOrderResponse toResponse(Order order) {
        List<AdminOrderItemResponse> items = order.getItems().stream()
                .map(item -> new AdminOrderItemResponse(item.getProductId(), item.getProductVariantId(),
                        item.getProductName(), item.getVariantDescription(), mediaUrls.url(item.getProductImage()),
                        item.getSku(), item.getQuantity(), item.getUnitPrice(), item.getTotalPrice()))
                .toList();
        DeliveryAddress address = order.getDeliveryAddress();
        return new AdminOrderResponse(order.getId(), order.getOrderNumber(), order.getStatus(), order.getFirstName(),
                order.getLastName(), order.getPhoneNumber(), address.getAddressLine(), address.getCity(),
                address.getPostalCode(), order.getNotes(), items, order.getTotalPrice(), order.getCreatedAt(),
                order.getUpdatedAt());
    }
}
