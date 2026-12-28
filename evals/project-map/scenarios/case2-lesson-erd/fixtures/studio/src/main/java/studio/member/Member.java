package studio.member;

import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.Table;
import java.util.HashSet;
import java.util.Set;
import studio.common.BaseTimeEntity;
import studio.lesson.Lesson;

@Entity
@Table(name = "member")
public class Member extends BaseTimeEntity {
    @Id @GeneratedValue
    private Long id;

    @Column(nullable = false, unique = true)
    private String email;

    private String name;

    @Embedded
    private Address address;

    @ManyToMany
    @JoinTable(name = "member_favorite_lesson",
            joinColumns = @JoinColumn(name = "member_id"),
            inverseJoinColumns = @JoinColumn(name = "lesson_id"))
    private Set<Lesson> favoriteLessons = new HashSet<>();

    protected Member() {
    }

    public Long getId() { return id; }
}
