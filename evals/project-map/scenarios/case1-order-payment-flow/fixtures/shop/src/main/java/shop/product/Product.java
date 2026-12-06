package shop.product;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "products")
public class Product {
    @Id
    private Long id;
    private long price;
    private int stock;

    protected Product() {
    }

    public void decreaseStock(int quantity) {
        if (stock < quantity) {
            throw new IllegalStateException("재고 부족");
        }
        stock -= quantity;
    }

    public Long getId() { return id; }
    public long getPrice() { return price; }
}
