#import "MRLibraryButton.h"

@interface MRLibraryButtonCell : NSButtonCell
@end

@implementation MRLibraryButtonCell
- (void)drawImage:(NSImage *)image withFrame:(NSRect)frame inView:(NSView *)controlView
{
    if (self.imagePosition == NSImageLeading && self.title.length) {
        frame.origin.x -= 4;
    }
    [super drawImage:image withFrame:frame inView:controlView];
}

- (void)drawFocusRingMaskWithFrame:(NSRect)cellFrame inView:(NSView *)controlView
{
    // Disabled: library buttons should not draw focus rings.
}
@end

@interface MRLibraryButton ()
@property (nonatomic, strong) NSTrackingArea *hoverArea;
@property (nonatomic) BOOL hovered;
@property (nonatomic) BOOL observingSystemColors;
@end

@implementation MRLibraryButton
+ (Class)cellClass { return MRLibraryButtonCell.class; }

- (void)registerSystemColorObserverIfNeeded
{
    if (self.observingSystemColors) return;
    self.observingSystemColors = YES;
    [[NSNotificationCenter defaultCenter] addObserver:self
                                             selector:@selector(refreshColors)
                                                 name:NSSystemColorsDidChangeNotification
                                               object:nil];
}

- (instancetype)initWithFrame:(NSRect)frameRect
{
    self = [super initWithFrame:frameRect];
    if (self) {
        self.focusRingType = NSFocusRingTypeNone;
        [self registerSystemColorObserverIfNeeded];
    }
    return self;
}

- (instancetype)initWithCoder:(NSCoder *)coder
{
    self = [super initWithCoder:coder];
    if (self) {
        self.focusRingType = NSFocusRingTypeNone;
        [self registerSystemColorObserverIfNeeded];
    }
    return self;
}

- (void)dealloc
{
    [[NSNotificationCenter defaultCenter] removeObserver:self name:NSSystemColorsDidChangeNotification object:nil];
}

- (NSFocusRingType)focusRingType
{
    return NSFocusRingTypeNone;
}

+ (instancetype)buttonWithTitle:(NSString *)title symbol:(NSString *)symbol target:(id)target action:(SEL)action
{
    MRLibraryButton *button = [self buttonWithTitle:title target:target action:action];
    button.focusRingType = NSFocusRingTypeNone;
    [button registerSystemColorObserverIfNeeded];
    button.translatesAutoresizingMaskIntoConstraints = NO;
    button.bordered = NO;
    button.wantsLayer = YES;
    button.layer.cornerRadius = 7;
    button.font = [NSFont systemFontOfSize:12 weight:NSFontWeightSemibold];
    [button setSymbol:symbol];
    button.alignment = NSTextAlignmentCenter;
    button.imagePosition = title.length ? NSImageLeading : NSImageOnly;
    button.imageHugsTitle = YES;
    [button refreshColors];
    return button;
}

- (void)viewDidChangeEffectiveAppearance
{
    [super viewDidChangeEffectiveAppearance];
    [self refreshColors];
}

- (void)viewDidMoveToWindow
{
    [super viewDidMoveToWindow];
    if (self.window) {
        [self refreshColors];
    }
}

- (void)setSymbol:(NSString *)symbol
{
    if (!symbol.length) {
        self.image = nil;
        return;
    }
    self.image = [[NSImage imageWithSystemSymbolName:symbol accessibilityDescription:nil]
                  imageWithSymbolConfiguration:[NSImageSymbolConfiguration configurationWithPointSize:12 weight:NSFontWeightMedium]];
}

- (void)setEmphasized:(BOOL)emphasized
{
    _emphasized = emphasized;
    [self refreshColors];
}

- (void)setAccentColor:(NSColor *)accentColor
{
    _accentColor = accentColor;
    [self refreshColors];
}

- (void)setEnabled:(BOOL)enabled
{
    [super setEnabled:enabled];
    self.alphaValue = enabled ? 1 : 0.42;
}

- (void)refreshColors
{
    dispatch_block_t apply = ^{
        if (self.accentColor) {
            NSColor *ink = self.accentColor;
            self.contentTintColor = ink;
            self.layer.backgroundColor = [ink colorWithAlphaComponent:(self.hovered ? 0.24 : 0.14)].CGColor;
            self.layer.borderWidth = 0.75;
            self.layer.borderColor = [ink colorWithAlphaComponent:0.42].CGColor;
        } else if (self.emphasized) {
            NSColor *accent = [NSColor controlAccentColor];
            self.contentTintColor = [NSColor whiteColor];
            self.layer.backgroundColor = [accent colorWithAlphaComponent:(self.hovered ? 1.0 : 0.88)].CGColor;
            self.layer.borderWidth = 0.75;
            self.layer.borderColor = [accent colorWithAlphaComponent:0.95].CGColor;
        } else {
            NSColor *ink = [NSColor colorWithWhite:0.9 alpha:1.0];
            self.contentTintColor = ink;
            self.layer.backgroundColor = [ink colorWithAlphaComponent:(self.hovered ? 0.18 : 0.07)].CGColor;
            self.layer.borderWidth = 0.75;
            self.layer.borderColor = [ink colorWithAlphaComponent:0.15].CGColor;
        }
    };
    if (@available(macOS 11.0, *)) {
        [self.effectiveAppearance performAsCurrentDrawingAppearance:apply];
    } else {
        apply();
    }
}

- (void)updateTrackingAreas
{
    [super updateTrackingAreas];
    if (self.hoverArea) [self removeTrackingArea:self.hoverArea];
    self.hoverArea = [[NSTrackingArea alloc] initWithRect:NSZeroRect options:NSTrackingActiveInKeyWindow | NSTrackingMouseEnteredAndExited | NSTrackingInVisibleRect owner:self userInfo:nil];
    [self addTrackingArea:self.hoverArea];
}

- (void)mouseEntered:(NSEvent *)event { self.hovered = YES; [self refreshColors]; }
- (void)mouseExited:(NSEvent *)event { self.hovered = NO; [self refreshColors]; }
@end
