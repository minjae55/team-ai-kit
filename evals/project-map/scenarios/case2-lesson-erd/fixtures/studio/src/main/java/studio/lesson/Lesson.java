package studio.lesson;

import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import studio.common.BaseTimeEntity;
import studio.reservation.Reservation;

@Entity
@Table(name = "lesson")
public class Lesson extends BaseTimeEntity {
    @Id @GeneratedValue
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "trainer_id", nullable = false)
    private Trainer trainer;

    private String title;
    private LocalDateTime startsAt;
    private int capacity;

    @OneToMany(mappedBy = "lesson")
    private List<Reservation> reservations = new ArrayList<>();

    protected Lesson() {
    }

    public Long getId() { return id; }
    public int getCapacity() { return capacity; }
}
