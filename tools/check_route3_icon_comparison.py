"""Compare three already exported P6 RGB frames. Never captures, scales, or sends images."""
import argparse
import json
import re
import sys
from dataclasses import dataclass
from pathlib import Path

MAX_FRAME = 4096 * 4096 * 3
HEADER = re.compile(rb'P6[ \t\r\n]+([1-9][0-9]{0,3})[ \t\r\n]+([1-9][0-9]{0,3})[ \t\r\n]+255(?:\r\n|[ \t\n])')


@dataclass(frozen=True)
class Frame:
    width: int
    height: int
    rgb: bytes

    def __post_init__(self):
        if not (1 <= self.width <= 4096 and 1 <= self.height <= 4096) or len(self.rgb) != self.width * self.height * 3:
            raise ValueError('invalid frame dimensions or payload')

    @classmethod
    def load(cls, path):
        with path.open('rb') as source:
            contents = source.read(MAX_FRAME + 129)
        header = HEADER.match(contents)
        if not header:
            raise ValueError('expected an unscaled P6 RGB frame with max value 255')
        return cls(int(header[1]), int(header[2]), contents[header.end():])

    def rows(self, rect):
        for y in range(rect.y, rect.y + rect.h):
            start = (y * self.width + rect.x) * 3
            yield self.rgb[start:start + rect.w * 3]


@dataclass(frozen=True)
class Rect:
    x: int
    y: int
    w: int
    h: int

    def inside(self, frame):
        return min(self.x, self.y) >= 0 and min(self.w, self.h) >= 2 and self.x + self.w <= frame.width and self.y + self.h <= frame.height

    def overlaps(self, other):
        return (self.x < other.x + other.w and other.x < self.x + self.w and
                self.y < other.y + other.h and other.y < self.y + self.h)

    @classmethod
    def parse(cls, text):
        if not re.fullmatch(r'[0-9]{1,4}(?:,[0-9]{1,4}){3}', text):
            raise argparse.ArgumentTypeError('rectangle must be x,y,width,height in original pixels')
        return cls(*map(int, text.split(',')))


def delta(frame_a, rect_a, frame_b, rect_b):
    changed = maximum = 0
    for first, second in zip(frame_a.rows(rect_a), frame_b.rows(rect_b)):
        if first == second:
            continue
        for i in range(0, len(first), 3):
            peak = max(abs(first[i + k] - second[i + k]) for k in range(3))
            if peak:
                changed += 1
                maximum = max(maximum, peak)
    return {'changed_pixels': changed, 'max_channel_delta': maximum}


def compare(before, during, after, native, sample, control):
    if any((f.width, f.height) != (before.width, before.height) for f in (during, after)):
        raise ValueError('all frames must have the same original dimensions')
    regions = (native, sample, control)
    if any(not r.inside(before) for r in regions) or any(a.overlaps(b) for i, a in enumerate(regions) for b in regions[i + 1:]):
        raise ValueError('regions must lie inside the frames and not overlap')
    if (native.w, native.h) != (sample.w, sample.h) or max(native.w, native.h) > 512:
        raise ValueError('icon regions must have the same pixel size, at most 512 px per side')

    def stable(rect):
        return not (delta(before, rect, during, rect)['changed_pixels'] or delta(before, rect, after, rect)['changed_pixels'])

    native_stable = stable(native)
    control_stable = stable(control)
    appeared = delta(before, sample, during, sample)
    residual = delta(before, sample, after, sample)
    appearance_delta = delta(during, native, during, sample)
    if not native_stable or not control_stable:
        verdict = 'inconclusive_changed_native_or_control'
    elif not appeared['changed_pixels']:
        verdict = 'inconclusive_no_visible_sample_change'
    elif residual['changed_pixels']:
        verdict = 'inconclusive_sample_region_not_restored'
    elif appearance_delta['changed_pixels']:
        verdict = 'visible_pixel_difference_review_backdrop_and_icon'
    else:
        verdict = 'exact_rgb_match_in_supplied_regions_only'
    return {'verdict': verdict, 'native_region_stable': native_stable, 'control_region_stable': control_stable,
            'sample_appearance': appeared, 'sample_residual': residual, 'sample_vs_native': appearance_delta}


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    for label in ('before', 'during', 'after'):
        cli.add_argument(label, type=Path)
    for label in ('native', 'sample', 'control'):
        cli.add_argument('--' + label, type=Rect.parse, required=True)
    args = cli.parse_args()
    try:
        result = compare(Frame.load(args.before), Frame.load(args.during), Frame.load(args.after), args.native, args.sample, args.control)
    except (OSError, ValueError) as error:
        cli.exit(2, f'Invalid comparison input: {error}\n')
    print(json.dumps(result, sort_keys=True))
    return 0 if result['verdict'] == 'exact_rgb_match_in_supplied_regions_only' else 1


if __name__ == '__main__':
    sys.exit(main())
