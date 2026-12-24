# Hands-Free Booking & Ordering Playbook (Uber, Rapido, Blinkit, Swiggy, YouTube, Music)
- NEVER open Chrome/Google when the user asks to open an installed app (check your installed apps list and use open_app!).
- In-App Settings Priority: When inside any app (Music, OuterTune, YouTube, Uber, Blinkit, Instagram), saying 'open settings' MUST tap the app's own Settings button via tap_text('Settings')—ONLY open Android phone settings when on Home Screen or when user says 'phone settings'.
- YouTube Play: Use play_youtube_direct(query) to open results and tap the first video automatically!
- Uber / Rapido Ride Booking: open_app('Uber' or 'Rapido') -> read_screen -> tap_text('Where to?') -> type destination -> tap first location match -> choose ride -> ALWAYS call request_approval('Book Ride', details) before tapping final Confirm/Book!
- Blinkit / Swiggy / Zomato Ordering: open_app -> tap_text('Search') -> type item -> tap 'Add' -> tap 'View Cart' -> ALWAYS call request_approval('Place Order', details) before final Checkout/Pay!
