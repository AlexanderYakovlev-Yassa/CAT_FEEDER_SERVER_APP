package pl.torun.alex.feeder.feeder_server.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;
import pl.torun.alex.feeder.feeder_server.entity.CustomAudio;

import java.util.List;

@Repository
public interface CustomAudioRepository extends JpaRepository<CustomAudio, Long> {

    interface CustomAudioMetadata {
        Long getId();
        String getName();
        Integer getDurationSeconds();
    }

    List<CustomAudio> findAllByOrderByCreatedAtDesc();

    @Query("SELECT c.id AS id, c.name AS name, c.durationSeconds AS durationSeconds " +
           "FROM CustomAudio c ORDER BY c.createdAt DESC")
    List<CustomAudioMetadata> findAllMetadataByOrderByCreatedAtDesc();
}
