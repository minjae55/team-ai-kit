package shop.order;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import shop.product.Product;

@Entity
@Table(name = "orders")
public class Order {
    @Id @GeneratedValue
    private Long id;
    private Long productId;
    private int quantity;
    private long amount;

    protected Order() {
    }

    static Order create(Product product, int quantity) {
        Order o = new Order();
        o.productId = product.getId();
        o.quantity = quantity;
        o.amount = product.getPrice() * quantity;
        return o;
    }

    public Long getId() { return id; }
    public long getAmount() { return amount; }
}
