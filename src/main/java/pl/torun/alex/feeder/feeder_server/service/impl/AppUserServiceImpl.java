package pl.torun.alex.feeder.feeder_server.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import pl.torun.alex.feeder.feeder_server.dto.AppUserDto;
import pl.torun.alex.feeder.feeder_server.repository.AppUserRepository;
import pl.torun.alex.feeder.feeder_server.entity.AppUser;
import pl.torun.alex.feeder.feeder_server.mapper.AppUserMapper;
import pl.torun.alex.feeder.feeder_server.service.AppUserService;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AppUserServiceImpl implements AppUserService {

    private final AppUserRepository repo;
    private final AppUserMapper mapper;
    private final PasswordEncoder passwordEncoder;

    @Override
    public List<AppUserDto> findAll() {
        return repo.findAll().stream().map(mapper::toDto).collect(Collectors.toList());
    }

    @Override
    public Optional<AppUserDto> findById(Long id) {
        return repo.findById(id).map(mapper::toDto);
    }

    @Override
    @Transactional
    public AppUserDto create(AppUserDto appUserDto) {
        if (!StringUtils.hasText(appUserDto.getPassword())) {
            throw new IllegalArgumentException("Password must not be blank");
        }
        AppUser entity = mapper.toEntity(appUserDto);
        entity.setId(null);
        entity.setPassword(passwordEncoder.encode(appUserDto.getPassword()));
        AppUser saved = repo.save(entity);
        return mapper.toDto(saved);
    }

    @Override
    @Transactional
    public AppUserDto update(Long id, AppUserDto appUserDto) {
        AppUser existing = repo.findById(id)
                .orElseThrow(() -> new NoSuchElementException("User not found: " + id));

        if (StringUtils.hasText(appUserDto.getUsername())) {
            existing.setUsername(appUserDto.getUsername().trim());
        }
        if (StringUtils.hasText(appUserDto.getPassword())) {
            existing.setPassword(passwordEncoder.encode(appUserDto.getPassword()));
        }
        existing.setBlocked(appUserDto.isBlocked());

        AppUser saved = repo.save(existing);
        return mapper.toDto(saved);
    }

    @Override
    public void delete(Long id) {
        repo.deleteById(id);
    }
}
