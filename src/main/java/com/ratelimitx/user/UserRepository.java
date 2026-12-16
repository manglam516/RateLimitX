package com.ratelimitx.user;

import java.util.Optional;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

interface UserRepository extends Repository<UserAccount, Long> {
    Optional<UserAccount> findByEmail(String email);

    @EntityGraph(attributePaths = "plan")
    Page<UserAccount> findAllBy(Pageable pageable);

    @EntityGraph(attributePaths = "plan")
    Optional<UserAccount> findById(Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from UserAccount u where u.id = :id")
    Optional<UserAccount> lockById(long id);

    // Only an email conflict is a duplicate. A missing FREE plan must fail the transaction.
    @Modifying
    @Query(value = """
            INSERT INTO users (name, email, password_hash, role, plan_id)
            VALUES (:name, :email, :hash, :role, (SELECT id FROM plans WHERE name = 'FREE'))
            ON CONFLICT (email) DO NOTHING
            """, nativeQuery = true)
    int insert(String name, String email, String hash, String role);
}
