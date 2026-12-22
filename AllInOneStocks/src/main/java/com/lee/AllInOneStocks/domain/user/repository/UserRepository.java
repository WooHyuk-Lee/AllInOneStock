package com.lee.AllInOneStocks.domain.user.repository;

import com.lee.AllInOneStocks.domain.user.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {

    // 이메일로 회원 정보 조회 (로그인 시 사용)
    // SQL: select * from users where email = ?
    Optional<User> findByEmail(String email);

    // 중복 가입 방지를 위한 존재 여부 확인 (회원가입 시 사용)
    // SQL: select count(*) from users where email = ?
    boolean existsByEmail(String email);
}
