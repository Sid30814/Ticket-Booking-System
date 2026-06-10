-- V2: Seed data for testing
INSERT INTO events (id, name, description, venue, event_date, total_seats, available_seats, price, status)
VALUES
  (uuid_generate_v4(), 'Cricket World Cup Final',   'ICC Cricket World Cup 2025 Final Match', 'Wankhede Stadium, Mumbai',    NOW() + INTERVAL '30 days', 100, 100, 2500.00, 'ACTIVE'),
  (uuid_generate_v4(), 'Coldplay India Tour',       'Music of the Spheres World Tour',        'DY Patil Stadium, Navi Mumbai', NOW() + INTERVAL '15 days',  50,  50, 8000.00, 'ACTIVE'),
  (uuid_generate_v4(), 'Tech Summit 2025',          'Annual technology conference',            'Bangalore International Centre', NOW() + INTERVAL '7 days',  200, 200,  500.00, 'ACTIVE');
