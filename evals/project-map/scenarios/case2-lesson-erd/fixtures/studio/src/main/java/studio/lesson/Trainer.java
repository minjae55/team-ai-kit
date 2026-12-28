package studio.lesson;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "trainer")
public class Trainer {
    @Id @GeneratedValue
    private Long id;
    private String name;
    private String specialty;

    protected Trainer() {
    }
}
