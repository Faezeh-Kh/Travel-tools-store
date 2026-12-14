package com.store.traveltools.order;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.store.traveltools.cart.Cart;
import com.store.traveltools.cart.CartItem;
import com.store.traveltools.cart.CartItemRepository;
import com.store.traveltools.cart.CartRepository;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.NotFoundException;
import com.store.traveltools.media.MediaUrls;
import com.store.traveltools.order.dto.OrderItemResponse;
import com.store.traveltools.order.dto.OrderResponse;
import com.store.traveltools.order.dto.PlaceOrderRequest;
import com.store.traveltools.product.Product;
import com.store.traveltools.product.ProductVariant;
import com.store.traveltools.product.ProductRepository;
import com.store.traveltools.product.ProductVariantRepository;

@Service
@Transactional(readOnly = true)
public class OrderService {

    // The largest value of order_items.total_price and orders.total_price, both NUMERIC(12, 2). A cart line has no
    // quantity limit except stock, so a large quantity of an expensive variant could otherwise overflow them.
    static final BigDecimal MAX_ORDER_TOTAL = new BigDecimal("9999999999.99");

    private final OrderRepository orderRepository;
    private final CartRepository cartRepository;
    private final CartItemRepository cartItemRepository;
    private final ProductVariantRepository productVariantRepository;
    private final ProductRepository productRepository;
    private final MediaUrls mediaUrls;

    public OrderService(OrderRepository orderRepository, CartRepository cartRepository,
            CartItemRepository cartItemRepository, ProductVariantRepository productVariantRepository,
            ProductRepository productRepository, MediaUrls mediaUrls) {
        this.orderRepository = orderRepository;
        this.cartRepository = cartRepository;
        this.cartItemRepository = cartItemRepository;
        this.productVariantRepository = productVariantRepository;
        this.productRepository = productRepository;
        this.mediaUrls = mediaUrls;
    }

    // Turns the cart into an order in one transaction: either everything below happens (stock reduced,
    // order saved, cart emptied) or, on any failure, nothing does.
    //
    // Unlike the cart's advisory stock check, this one is authoritative. Lock order matters:
    // 1. The cart row, which serializes this with edits to the same cart and with a second submit of it
    //    (that one then finds the cart empty, so a double click can't create two orders).
    // 2. The cart's variant rows, sorted by id, before anything else loads them, so the stock read below
    //    is the value at lock time and concurrent checkouts can't both sell the same last unit.
    // 3. Their products, sorted by id, with a shared lock (FOR SHARE): checkouts don't block each other, but a
    //    product status change (FOR UPDATE, AdminProductService) and a checkout wait for each other. So a
    //    checkout reads the product's status as committed - never one a deactivation is about to change - even
    //    for a variant created after that deactivation locked the product's existing variants.
    // The order cart -> variants -> products is the one in PROJECT.md, so these locks can't deadlock with
    // admin changes.
    @Transactional
    public OrderResponse placeOrder(UUID cartId, PlaceOrderRequest request) {
        Cart cart = lockCart(cartId);
        List<Long> variantIds = cartItemRepository.findProductVariantIdsByCartId(cart.getId());
        if (variantIds.isEmpty()) {
            throw new ConflictException("The cart is empty.");
        }
        List<ProductVariant> lockedVariants = productVariantRepository.lockAllByIdOrderById(variantIds);
        productRepository.lockAllForShareByIdOrderById(lockedVariants.stream()
                .map(variant -> variant.getProduct().getId())
                .distinct()
                .toList());
        // Cannot happen while cart_items' foreign key blocks deleting a variant that is in a cart and every cart
        // change takes the cart lock held above. If it ever does, that is a data bug, not something the
        // customer did, so it fails as a 500 rather than a "no longer available" 409.
        if (lockedVariants.size() != variantIds.size()) {
            throw new IllegalStateException(
                    "Cart %s references product variants that no longer exist.".formatted(cart.getId()));
        }

        // Fetches the same, now locked, variant instances: the persistence context returns one object per row.
        List<CartItem> cartItems = cartItemRepository.findByCartIdOrderByIdAsc(cart.getId());
        Order order = new Order(request.firstName(), request.lastName(), request.phoneNumber(),
                new DeliveryAddress(request.address(), request.city(), request.postalCode()),
                blankToNull(request.notes()));
        for (CartItem cartItem : cartItems) {
            ProductVariant variant = cartItem.getProductVariant();
            int quantity = cartItem.getQuantity();
            requirePurchasable(variant, quantity);
            variant.decreaseStock(quantity);
            order.addItem(toOrderItem(variant, quantity));
        }
        // Each line total is at most the order total (prices are never negative), so this covers both columns.
        if (order.getTotalPrice().compareTo(MAX_ORDER_TOTAL) > 0) {
            throw new ConflictException("The order total is too large; please split it into smaller orders.");
        }

        Order saved = orderRepository.save(order);
        // The cart row itself is kept, so the visitor's cart cookie stays valid for their next purchase.
        cartItemRepository.deleteAll(cartItems);
        return toResponse(saved);
    }

    // The customer-facing read: an order's details (name, phone, address) are only reachable through its
    // random access token, never through the guessable order number.
    public OrderResponse getOrder(UUID accessToken) {
        return orderRepository.findByAccessToken(accessToken)
                .map(this::toResponse)
                .orElseThrow(() -> new NotFoundException("Order not found."));
    }

    private Cart lockCart(UUID cartId) {
        if (cartId == null) {
            throw new NotFoundException("Cart not found.");
        }
        return cartRepository.lockById(cartId).orElseThrow(() -> new NotFoundException("Cart not found."));
    }

    private static void requirePurchasable(ProductVariant variant, int quantity) {
        if (!variant.isActive() || !variant.getProduct().isActive()) {
            throw new ConflictException("%s is no longer available.".formatted(variant.getSku()));
        }
        if (quantity > variant.getStockQuantity()) {
            throw new ConflictException(
                    "Only %d unit(s) of %s are available.".formatted(variant.getStockQuantity(), variant.getSku()));
        }
    }

    // Copies everything the order needs to show later, at today's price - prices sent by the client are
    // never used.
    private static OrderItem toOrderItem(ProductVariant variant, int quantity) {
        Product product = variant.getProduct();
        // The main image's file name: the file is never deleted (ImageStorage), so the order keeps showing it.
        return new OrderItem(product.getId(), variant.getId(), product.getName(),
                ProductVariant.describe(variant.getAttributes()), product.getPrimaryImageFile(), variant.getSku(),
                quantity, variant.getPrice());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private OrderResponse toResponse(Order order) {
        List<OrderItemResponse> items = order.getItems().stream()
                .map(item -> new OrderItemResponse(item.getProductName(), item.getVariantDescription(),
                        mediaUrls.url(item.getProductImage()), item.getSku(), item.getQuantity(), item.getUnitPrice(),
                        item.getTotalPrice()))
                .toList();
        DeliveryAddress address = order.getDeliveryAddress();
        return new OrderResponse(order.getOrderNumber(), order.getAccessToken(), order.getStatus(),
                order.getFirstName(), order.getLastName(), order.getPhoneNumber(), address.getAddressLine(),
                address.getCity(), address.getPostalCode(), order.getNotes(), items, order.getTotalPrice(),
                order.getCreatedAt());
    }
}
