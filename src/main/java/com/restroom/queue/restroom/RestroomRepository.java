package com.restroom.queue.restroom;
import java.util.List;
import org.springframework.data.jpa.repository.*;
import jakarta.persistence.LockModeType;
public interface RestroomRepository extends JpaRepository<Restroom,Long> {
 @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select r from Restroom r order by r.id") List<Restroom> lockAll();
}
