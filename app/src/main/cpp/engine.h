#pragma once
#include <cstdint>
#include <vector>

/** Everything about one RAW burst that its bands share; mirrors the fields of RawMerger. */
struct Burst {
    struct Frame {
        const uint16_t *px = nullptr;
        float exposure = 1, shot = 0, read = 0;
        /** Fine corrections per place in the 2x2 cell; see FrameMatch.java. */
        float match[4] = {1, 1, 1, 1}, zero[4] = {};
        /** Movement grid as in RawFlow; empty for the reference. */
        std::vector<float> dx, dy;
    };
    std::vector<Frame> frames;
    int own = 0;
    /** Sensor size as stored, even sensor size, half size, photo width. */
    int stride = 0, w = 0, h = 0, cw = 0, ch = 0, ow = 0;
    int cols = 0, rows = 0;
    float black[4] = {}, white = 0;
    int plane[4] = {}, offX[4] = {}, offY[4] = {}, cellOf[4] = {};
    float balance[4] = {}, low[4] = {}, gains[3] = {}, matrix[9] = {};
    float shortest = 1, floor = 0, share = 0, gain = 1;
    std::vector<float> kernel;
    std::vector<float> shading;
    int shadingCols = 0, shadingRows = 0;
    /** The table behind Curves.encoded. */
    std::vector<float> encoded;
    float encodedStep = 0, encodedMost = 0;
    int encodedCount = 0;
    int height = 0;
};

/** Develops photo rows from..to into the three planes of a Merged. */
void developBand(const Burst &b, int from, int to, const float *mapX, const float *mapY, int h0,
        int h1, uint16_t *y, int16_t *cb, int16_t *cr, double *stats);

/** RawFlow.refine for rows from..to of blocks; dx and dy hold the start and receive the result. */
void refineBlocks(const uint8_t *ref, const uint8_t *alt, int w, int h, int cols, int from, int to,
        float *dx, float *dy);

struct Net;
Net *makeNet(const float *weights, int count);
void freeNet(Net *n);

/** One tile through the night network; the parts that touch the photo are apart from the work. */
struct Tile;
Tile *makeTile();
void freeTile(Tile *t);
int tileCoreWidth();
int tileCoreHeight();
void loadTile(Tile *t, const uint16_t *y, const int16_t *cb, const int16_t *cr, int w, int cw,
        int ch, int x0, int y0);
void runTile(const Net *n, Tile *t);
/** oy, ocb and ocr receive only the tile's own part, x1 - x0 cells wide. */
void storeTile(const Tile *t, const uint16_t *y, const int16_t *cb, const int16_t *cr, uint16_t *oy,
        int16_t *ocb, int16_t *ocr, int w, int cw, int x0, int y0, int x1, int y1, float amount);
