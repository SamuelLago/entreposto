package br.edu.b2b.common;

import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice
public class Errors {
  @ExceptionHandler(Problem.class)
  ResponseEntity<?> problem(Problem e) {
    return ResponseEntity.status(e.status)
        .body(Map.of("message", e.getMessage(), "status", e.status));
  }

  @ExceptionHandler(DataIntegrityViolationException.class)
  ResponseEntity<?> constraint() {
    return ResponseEntity.status(409)
        .body(Map.of("message", "Conflito de unicidade ou referência. Confira os dados."));
  }

  @ExceptionHandler({IllegalArgumentException.class, ClassCastException.class})
  ResponseEntity<?> invalid() {
    return ResponseEntity.badRequest().body(Map.of("message", "Formato de entrada inválido."));
  }
}
