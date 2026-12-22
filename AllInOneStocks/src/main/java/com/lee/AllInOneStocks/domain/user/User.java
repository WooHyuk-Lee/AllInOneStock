package com.lee.AllInOneStocks.domain.user;

import com.lee.AllInOneStocks.domain.account.Account;
import com.lee.AllInOneStocks.global.common.BaseTimeEntity;
import jakarta.persistence.*;
import lombok.*;

@Entity
@Getter // user.getPassword() 사용을 위해 필수
@Builder // User.builder() 사용을 위해 필수
@NoArgsConstructor(access = AccessLevel.PROTECTED) // JPA 필수
@AllArgsConstructor // Builder 패턴 사용 시 필수
@Table(name = "users")
public class User extends BaseTimeEntity { // created_at 자동 관리 상속

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "user_id")
    private Long id;

    @Column(nullable = false, unique = true)
    private String email;

    @Column(nullable = false)
    private String nickname;

    @Column(nullable = false)
    private String password;

    // Legacy rows may have null; they never receive administrator privileges.
    @Enumerated(EnumType.STRING)
    @Builder.Default
    private UserRole role = UserRole.USER;

    public UserRole getRole() {
        return role == null ? UserRole.USER : role;
    }

    @Enumerated(EnumType.STRING)
    private SocialType provider;

    // 연관관계 매핑 (User가 삭제되면 자산정보도 삭제)
    @OneToOne(mappedBy = "user", cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    private Account account;

    private enum SocialType {
        LOCAL, KAKAO, GOOGLE, NAVER
    }
}
