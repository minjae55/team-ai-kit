package shop.order;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import shop.payment.PaymentService;
import shop.product.Product;
import shop.product.ProductRepository;

@Service
public class OrderService {
    private final ProductRepository productRepository;
    private final OrderRepository orderRepository;
    private final PaymentService paymentService;
    private final ApplicationEventPublisher eventPublisher;

    public OrderService(ProductRepository productRepository, OrderRepository orderRepository,
                        PaymentService paymentService, ApplicationEventPublisher eventPublisher) {
        this.productRepository = productRepository;
        this.orderRepository = orderRepository;
        this.paymentService = paymentService;
        this.eventPublisher = eventPublisher;
    }

    @Transactional
    public Order placeOrder(OrderRequest request) {
        Product product = productRepository.findById(request.productId())
                .orElseThrow(() -> new IllegalArgumentException("상품 없음"));
        product.decreaseStock(request.quantity());
        Order order = orderRepository.save(Order.create(product, request.quantity()));
        paymentService.pay(order);
        eventPublisher.publishEvent(new OrderPlacedEvent(order.getId()));
        return order;
    }
}
